### SiteVault v1.2.0-beta.1 (formerly DeckVault)

#### What's New
- **Renamed to SiteVault:** Refreshed branding, strings, notifications, share bundles (`.sitevault.zip`, still compatible with `.deckvault.zip`), and documentation around cloning websites offline first—with interactive web decks, HTML5/Flash games, docs, and web apps as core use cases. Installs cleanly **in-place** over DeckVault with your saved library preserved.
- **Folders & Categories:** Organize saved sites with a scrollable filter chip bar (**All**, custom folders, **Uncategorized**, **+ Folder**), clickable folder badges on each card, folder selection in Clone & Import, **Move to Folder**, and safe **Rename / Delete Folder** (deleting a folder keeps all site files in Uncategorized).

#### Code Review Fixes & Reliability
- **Safe Re-sync Staging:** `DeckCrawler` now downloads into a staging folder and swaps atomically only after succeeding, so a failed or canceled re-sync no longer wipes your existing offline copy.
- **Better Flash & HTML5 Game Support:** Expanded crawler extensions and local MIME types (`.wasm` served as `application/wasm`, `.swf`, `.mjs`, `.data`, `.unityweb`, `.pck`, `.webmanifest`, audio formats), plus `<param name="movie">` discovery and improved `srcset`/CSS `url()` longest-first rewriting.
- **Local Server Fixes:** Fixed gzipped directory index routes (`/subpage/` → `index.html.gz`), preserved literal `+` characters in filenames, tightened path traversal checks across `LocalDeckServer`, `DeckShareHelper`, and PDF viewing, added suffix HTTP `Range` support, and switched to a bounded thread pool with atomic catch-up writes.
- **Concurrency & UI Polish:** Shared lock + atomic JSON writes in `DeckRepository`, thread-safe `DateTimeFormatter` in `DebugLogger`, `ListAdapter` + `DiffUtil` in `DeckAdapter`, removed deprecated WebView `databaseEnabled`, and reduced PDF viewer bitmap memory usage.
- **Modern Repo & CI:** Added `.gitignore`, Gradle 8.9 wrapper (`./gradlew`), JVM unit tests, and Git-based GitHub Actions builds/releases (no more `.zip` upload loop).
