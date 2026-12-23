# SiteVault *(formerly DeckVault)*

**Offline Website Cloner, Folder Organizer, Media Optimizer, Local Server & Launcher for Android**

SiteVault is a native Kotlin Android app that clones websites directly onto your phone or tablet so they run 100% offline—no PC or command line required.

It works for all kinds of self-contained web content, including:
- **Interactive web decks** (e.g., Adobe InDesign `in5` presentations with lazy-loaded graphics, flip cards, pop-ups, PDFs, and embedded videos)
- **HTML5 & Flash/Ruffle web games** (including `.wasm`, `.swf`, `.data`, `.unityweb`, `.pck`, and audio assets)
- **Reference docs, guides, and lightweight web apps**

> Existing **DeckVault** users can install **SiteVault** directly on top of their current app—the Android package ID, signing key, and saved offline library stay fully compatible.

---

## Key Features

### 1. Deep Background Website Cloner (`DeckCrawler` + `DeckDownloadService`)
- Paste any URL (or share a link straight from your browser into SiteVault) and tap **Save Offline**.
- Sequential foreground download queue lets you clone multiple websites back-to-back.
- Discovers HTML (`src`, `data-src`, `data-aniurl`, `srcset`, `poster`, `<param name="movie">`, `onclick`), CSS (`url()`, `@import`), and JavaScript asset paths, including `.swf`, `.wasm`, `.mjs`, `.data`, `.unityweb`, `.pck`, `.webmanifest`, audio, fonts, and PDFs.
- Filters out soft-404 HTML error pages and uses safe staging directories so a failed or canceled **Re-sync** never wipes your existing working offline copy.

### 2. Folders & Categories (`DeckRepository` + `MainActivity`)
- Organize saved websites using custom folders via a scrollable filter chip bar (**All**, custom folders, **Uncategorized**, and **+ Folder**).
- Assign a folder while cloning or importing, tap a card's folder badge (or **More → Move to Folder**) to move items anytime, and long-press a chip (or tap **Edit folder**) to rename or delete a folder safely without deleting site files.
- Backed by thread-safe atomic JSON writes to protect your library index during concurrent downloads and optimizations.

### 3. Self-Contained Storage Compression (`DeckOptimizer` + `DeckOptimizationService`)
Each saved site stays 100% self-contained in its own folder and can be compressed using **Lossless**, **Balanced**, or **Compact** presets:
- **Transparent WebP Images:** Converts PNG/JPG assets into WebP (preserving transparency) while serving original filenames via `LocalDeckServer`.
- **Hardware Video Re-Encoding (Jetpack Media3):** Shrinks large `.mp4`/`.mov` videos down to mobile-friendly 1080p/720p H.264/AAC.
- **Transparent On-Disk GZIP:** Compresses HTML, CSS, JS, JSON, and SVG files on disk and serves them with `Content-Encoding: gzip` (including directory routes like `/subpage/` → `subpage/index.html.gz`).
- **Safe Copy Mode & Storage Inspector:** Inspect per-site storage usage (**More → Storage Info**) and test compression on a copy (**Keep original**) before replacing originals.

### 4. On-Demand Local IPv4 Web Server (`LocalDeckServer`)
- Spins up a bounded loopback HTTP server on `127.0.0.1` only while a site is open (zero background battery drain).
- Serves `.wasm` with `application/wasm`, `.swf` with `application/x-shockwave-flash`, and full **HTTP `206 Partial Content`** byte-range streaming (including suffix ranges).
- **Hybrid Catch-Up Mode:** Toggle **Catch-Up: ON** from the viewer's floating **Menu** while online to permanently cache dynamically loaded assets missed during crawling.

### 5. Sharing, Shortcuts & Dual-Channel Updates
- **1-Tap Home Screen Shortcuts:** Pin any cloned website to your Android home screen as a standalone full-screen icon.
- **Built-In Offline PDF Viewer:** Opens linked PDFs natively offline via Android's `PdfRenderer`.
- **Quick Share / ZIP Bundles:** Export any site (including its folder metadata) into a `.sitevault.zip` bundle via **More → Share (Quick Share / ZIP)**. Import accepts both `.sitevault.zip` and legacy `.deckvault.zip` bundles.
- **Official + Beta GitHub Releases:** Checks [GitHub Releases](https://github.com/wasney/DeckVault/releases) on launch or manually in **Settings**, with opt-in Beta / Pre-release support.

---

## Installation

1. Open the **[Releases](https://github.com/wasney/DeckVault/releases)** page on your Android phone or tablet.
2. Download the latest `SiteVault-vX.Y.Z-release.apk` (or opt into Beta builds in **Settings**).
3. Tap the APK to install (allow **Install unknown apps** when prompted).

## Development & CI

```bash
./gradlew testDebugUnitTest lintDebug assembleRelease
```

GitHub Actions automatically runs unit tests, Android Lint, and signed release APK builds on pushes and pull requests to `main`, and publishes Official or Beta GitHub Releases when pushing `v*` tags (or via manual workflow dispatch).
