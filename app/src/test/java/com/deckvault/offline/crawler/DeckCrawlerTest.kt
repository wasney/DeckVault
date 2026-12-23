package com.deckvault.offline.crawler

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DeckCrawlerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `crawls web app, flash params, wasm, srcset, plus paths, and skips soft 404`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/app/index.html" -> MockResponse()
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html>
                              <head>
                                <title>Flash & WASM Demo</title>
                                <link rel="stylesheet" href="style.css">
                              </head>
                              <body>
                                <object data="game.swf">
                                  <param name="movie" value="flash/menu.swf">
                                </object>
                                <img src="missing.png" srcset="$baseUrl/outside/logo.png 1x, $baseUrl/outside/logo-2x.png 2x">
                                <a href="a+b.txt">Notes</a>
                                <script src="app.js"></script>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    "/app/style.css" -> MockResponse()
                        .addHeader("Content-Type", "text/css")
                        .setBody("body { background: url($baseUrl/outside/bg.png); }")

                    "/app/app.js" -> MockResponse()
                        .addHeader("Content-Type", "application/javascript")
                        .setBody("const engine = 'wasm/engine.wasm';")

                    "/app/game.swf", "/app/flash/menu.swf" -> MockResponse()
                        .addHeader("Content-Type", "application/x-shockwave-flash")
                        .setBody(Buffer().writeUtf8("FWS"))

                    "/app/wasm/engine.wasm" -> MockResponse()
                        .addHeader("Content-Type", "application/wasm")
                        .setBody(Buffer().write(byteArrayOf(0x00, 0x61, 0x73, 0x6D)))

                    "/app/missing.png" -> MockResponse()
                        .addHeader("Content-Type", "text/html")
                        .setBody("<html>Not Found</html>")

                    "/app/a+b.txt" -> MockResponse()
                        .addHeader("Content-Type", "text/plain")
                        .setBody("plus-content")

                    "/outside/bg.png", "/outside/logo.png", "/outside/logo-2x.png" -> MockResponse()
                        .addHeader("Content-Type", "image/png")
                        .setBody(Buffer().write(byteArrayOf(1, 2, 3)))

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val outputDir = File(tempFolder.newFolder("out"), "demo_site")
        val crawler = DeckCrawler(OkHttpClient())
        val saved = crawler.crawlDeck(
            deckId = "demo1",
            sourceUrlString = "$baseUrl/app/index.html",
            customTitle = null,
            includeExternalMedia = true,
            outputDir = outputDir,
            category = "Flash Games",
            onProgress = {}
        )

        assertEquals("Flash & WASM Demo", saved.title)
        assertEquals("Flash Games", saved.category)
        assertTrue(File(outputDir, "game.swf").exists())
        assertTrue(File(outputDir, "flash/menu.swf").exists())
        assertTrue(File(outputDir, "wasm/engine.wasm").exists())
        assertTrue(File(outputDir, "a+b.txt").exists())
        assertFalse(File(outputDir, "missing.png").exists())

        val host = server.url("/").host
        val html = File(outputDir, "index.html").readText()
        assertTrue("Expected rewritten 1x srcset in:\n$html", html.contains("/_ext/$host/outside/logo.png 1x"))
        assertTrue("Expected rewritten 2x srcset in:\n$html", html.contains("/_ext/$host/outside/logo-2x.png 2x"))

        val css = File(outputDir, "style.css").readText()
        assertTrue("Expected rewritten CSS background url in:\n$css", css.contains("/_ext/$host/outside/bg.png"))
    }

    @Test
    fun `failed resync preserves existing offline directory intact`() = runTest {
        val parent = tempFolder.newFolder("resync")
        val existingDir = File(parent, "site1").apply { mkdirs() }
        val sentinel = File(existingDir, "index.html").apply { writeText("<html>Original Copy</html>") }

        server.enqueue(MockResponse().setResponseCode(500).setBody("Server Error"))

        val crawler = DeckCrawler(OkHttpClient())
        var failed = false
        try {
            crawler.crawlDeck(
                deckId = "site1",
                sourceUrlString = server.url("/index.html").toString(),
                customTitle = "Keep Me",
                includeExternalMedia = true,
                outputDir = existingDir,
                category = "Work",
                onProgress = {}
            )
        } catch (_: IOException) {
            failed = true
        }

        assertTrue("Expected crawlDeck to throw IOException on failed entry page", failed)
        assertTrue(sentinel.exists())
        assertEquals("<html>Original Copy</html>", sentinel.readText())
        val leftoverDirs = parent.listFiles()?.filter { it.name.contains("staging") || it.name.contains(".bak_") }.orEmpty()
        assertTrue("Expected no leftover staging/backup directories: $leftoverDirs", leftoverDirs.isEmpty())
    }
}
