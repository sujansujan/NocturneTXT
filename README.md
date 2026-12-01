# NocturneTXT — Plain-Text Audiobook Release Tracker (v3.2.1)

A lean, zero-bloat native Android app inspired by [Plain Text Sports](https://plaintextsports.com/) with official [Dracula and Alucard](https://draculatheme.com/spec) themes for tracking upcoming Audible releases (`api.audible.<region>/1.0/catalog/products`).

## Key Highlights in v3.2.1
1. **Persistent Mark-as-Read, ASCII Analytics & Export (`READ:N`)**: 1-tap `[ Mark Read ]` + `[ UNDO ]`, monthly listening log with expandable ASCII velocity bar charts, top authors/narrators, and `.md` / `.csv` export.
2. **Series Reading-Order Timeline Drawer**: Open `[ BOOKS ]` on any followed series (or from the card `[ MENU ]`) to view the full catalog reading order (`#1..#N`) and update reading progress inline.
3. **Power-User `/` Filter & ASCII Pull-to-Refresh**: Filter locally with instant syntax (`nar:baldree`, `aut:wight`, `ser:cradle`, `>20h`, `<10h`, `tba`, `abb`, `pin`) and pull down on the feed (`v PULL TO SYNC`) for one-handed refreshes.
4. **Pure-Text Home Screen Widget & Multi-Channel Alerts**: Monospace Dracula/Alucard radar widget (`NEXT`, `UP`, `<=30d`, next 4 drops) plus separate Android Notification Channels for Release Drops, Catalog Changes (`MOVED` / `NAR!`), and AudioBookBay (`ABB`) with a direct `[ Mark Read ]` notification action.
5. **Expanded Markets, Multi-Contributor Follow & Custom ABB Mirror**: Supports 11 Audible regions (US, IN, UK, CA, AU, DE, FR, JP, ES, IT, BR), co-author & dual-narrator following, and configurable ABB mirror fallback.
6. **Hardened Architecture & Signing**: Modular Compose UI + `TrackerViewModel`, singleton `ReleaseRepository`, Room DB v9 (`lastSyncedEpochMs` cleanup), byte-capped concurrent cover loader, atomic disk cache, JUnit tests, and signed GitHub Releases (`NocturneTXT-v3.2.1-release.apk`).
