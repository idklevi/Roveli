# Library appearance implementation — Build 2068

## Changes

- Reused `AppSettings`, existing list-mode and grid-size preferences, shared book list item layouts, cover image loading, progress indicators and badges.
- Added `library_cover_scale`, `library_cover_corners` and `library_grid_titles`. Defaults preserve previous rendering.
- Added a preview that inflates the shared Grid, List and Detailed list item layouts.
- Applied cover settings and list-mode behavior to series rows and shared list renderers.
- Added compact row reading progress and accessible content descriptions.
- Corrected the requested English appearance labels and saved-content wording.

## Verification

- `:app:compileDebugKotlin :app:assembleDebug` — passed.
- `:app:testReleaseUnitTest :app:lintRelease` — passed.
- Parsed 47 test XML reports: 486 tests, 0 failures, 0 errors, 2 skipped.
- Release lint: 630 warnings, 0 errors; none point to files changed for this work.
- `git diff --check` — passed.
- Disposable API 36 emulator: Grid, List and Detailed list previews displayed; Fit/Fill selection, all corner choices, hidden grid titles, progress and badge display inspected.
- Dark AMOLED Appearance screen and preview inspected. Selected Grid, Fit, More rounded, hidden title, Dark theme and AMOLED option persisted through force-stop and process restart.
- Actual emulator screenshots and comparison sheet: [appearance assets](assets/appearance/).

## Limits

- Emulator had no populated mixed EPUB/comic/manga library. Content-specific data in History, Favourites, Search, Local and series was not end-to-end exercised with imported files.
- No physical device or OEM launcher was used.
- Existing non-English translations were not revised; requested terminology corrections cover English resources only.
- This is source build 2068. It is not yet a signed or published APK. The existing Preview 2 download remains build 2067.

## Release configuration

Version name remains `1.0.0`; version code is `2068`. Application ID and ABI filters are unchanged. Release signing requires the owner-managed key and private password entry. Do not use the debug signer for distribution.
