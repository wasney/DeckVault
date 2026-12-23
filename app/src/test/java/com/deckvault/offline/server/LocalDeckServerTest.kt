package com.deckvault.offline.server

import com.deckvault.offline.model.SavedDeck
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.util.zip.GZIPOutputStream

class LocalDeckServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var siteDir: File
    private lateinit var siblingDir: File
    private lateinit var server: LocalDeckServer
    private var port: Int = -1

    @Before
    fun setUp() {
        val root = tempFolder.newFolder("sites")
        siteDir = File(root, "site").apply { mkdirs() }
        siblingDir = File(root, "site_evil").apply { mkdirs() }
        File(siblingDir, "secret.txt").writeText("TOP_SECRET")
        File(root, "outer.txt").writeText("OUTER_SECRET")

        File(siteDir, "index.html").writeText("<html><body>Hello</body></html>")
        File(siteDir, "engine.wasm").writeBytes(byteArrayOf(0x00, 0x61, 0x73, 0x6D))
        File(siteDir, "game.swf").writeBytes(byteArrayOf(0x46, 0x57, 0x53))
        File(siteDir, "a+b.txt").writeText("plus-ok")
        File(siteDir, "range.bin").writeText("0123456789")
        File(siteDir, "hero.png.webp").writeBytes(byteArrayOf(1, 2, 3, 4))

        val subDir = File(siteDir, "subpage").apply { mkdirs() }
        val gzBytes = ByteArrayOutputStream().also { baos ->
            GZIPOutputStream(baos).use { it.write("<h1>Subpage OK</h1>".toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        File(subDir, "index.html.gz").writeBytes(gzBytes)

        val deck = SavedDeck(
            id = "test",
            title = "Test Site",
            sourceUrl = "https://example.com/",
            baseDirUrl = "https://example.com/",
            entryFile = "index.html",
            fileCount = 7,
            totalBytes = 100L,
            savedAtMillis = 1L
        )
        server = LocalDeckServer(siteDir, deck)
        port = server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private data class RawResponse(val statusLine: String, val headers: Map<String, String>, val body: ByteArray)

    private fun rawGet(path: String, extraHeaders: Map<String, String> = emptyMap()): RawResponse {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5000
            val req = buildString {
                append("GET $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                extraHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()

            val allBytes = socket.getInputStream().readBytes()
            val sep = "\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
            val idx = indexOfBytes(allBytes, sep)
            val headText = String(allBytes, 0, idx, Charsets.ISO_8859_1)
            val body = allBytes.copyOfRange(idx + sep.size, allBytes.size)
            val lines = headText.split("\r\n")
            val headers = lines.drop(1).associate {
                it.substringBefore(":").lowercase() to it.substringAfter(":").trim()
            }
            return RawResponse(lines.first(), headers, body)
        }
    }

    private fun indexOfBytes(data: ByteArray, pattern: ByteArray): Int {
        outer@ for (i in 0..(data.size - pattern.size)) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }

    @Test
    fun `serves wasm, swf, plus filename, and webp sidecar with expected MIME types`() {
        val wasm = rawGet("/engine.wasm")
        assertTrue(wasm.statusLine.contains("200"))
        assertEquals("application/wasm", wasm.headers["content-type"])

        val swf = rawGet("/game.swf")
        assertTrue(swf.statusLine.contains("200"))
        assertEquals("application/x-shockwave-flash", swf.headers["content-type"])

        val plus = rawGet("/a+b.txt")
        assertTrue(plus.statusLine.contains("200"))
        assertEquals("plus-ok", String(plus.body, Charsets.UTF_8))

        val webp = rawGet("/hero.png")
        assertTrue(webp.statusLine.contains("200"))
        assertEquals("image/webp", webp.headers["content-type"])
        assertEquals(4, webp.body.size)
    }

    @Test
    fun `serves gzipped directory index sidecar both compressed and decompressed`() {
        val gz = rawGet("/subpage/", mapOf("Accept-Encoding" to "gzip"))
        assertTrue(gz.statusLine.contains("200"))
        assertEquals("gzip", gz.headers["content-encoding"])
        assertEquals("text/html; charset=utf-8", gz.headers["content-type"])

        val plain = rawGet("/subpage/")
        assertTrue(plain.statusLine.contains("200"))
        assertEquals(null, plain.headers["content-encoding"])
        assertEquals("<h1>Subpage OK</h1>", String(plain.body, Charsets.UTF_8))
    }

    @Test
    fun `blocks path traversal and sibling prefix bypass`() {
        val parentTraversal = rawGet("/../outer.txt")
        assertTrue(parentTraversal.statusLine.contains("403"))

        val siblingTraversal = rawGet("/../site_evil/secret.txt")
        assertTrue(siblingTraversal.statusLine.contains("403"))
    }

    @Test
    fun `handles normal, open-ended, suffix, and invalid HTTP ranges`() {
        val normal = rawGet("/range.bin", mapOf("Range" to "bytes=0-3"))
        assertTrue(normal.statusLine.contains("206"))
        assertEquals("bytes 0-3/10", normal.headers["content-range"])
        assertEquals("0123", String(normal.body, Charsets.UTF_8))

        val openEnd = rawGet("/range.bin", mapOf("Range" to "bytes=7-"))
        assertTrue(openEnd.statusLine.contains("206"))
        assertEquals("bytes 7-9/10", openEnd.headers["content-range"])
        assertEquals("789", String(openEnd.body, Charsets.UTF_8))

        val suffix = rawGet("/range.bin", mapOf("Range" to "bytes=-4"))
        assertTrue(suffix.statusLine.contains("206"))
        assertEquals("bytes 6-9/10", suffix.headers["content-range"])
        assertEquals("6789", String(suffix.body, Charsets.UTF_8))

        val outOfRange = rawGet("/range.bin", mapOf("Range" to "bytes=99-120"))
        assertTrue(outOfRange.statusLine.contains("416"))

        val emptyDash = rawGet("/range.bin", mapOf("Range" to "bytes=-"))
        assertTrue(emptyDash.statusLine.contains("416"))
    }
}
