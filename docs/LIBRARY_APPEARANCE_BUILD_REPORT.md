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
- Targeted `AppBackupAgentTest.backupAndRestoreLibraryAppearancePreferences` instrumentation test passed on API 36, restoring FIT scaling, ROUND corners and hidden titles through the user-backup settings section.
- Dark AMOLED Appearance screen and preview inspected. Selected Grid, Fit, More rounded, hidden title, Dark theme and AMOLED option persisted through force-stop and process restart.
- Actual emulator screenshots and comparison sheet: [appearance assets](assets/appearance/).
- `:app:assembleRelease` — passed with minification/resource shrinking; output remains unsigned pending owner password entry.
- Release APK inspection: 22,993,942 bytes (about 21.9 MiB); package `io.github.kotatsuredo.lnreader`, version `1.0.0` / `2068`, min SDK 23, ARM64 and ARMv7. `zipalign -c -v 4` passed.
- The optimized APK is about 2.1 MiB larger than the previously reported 19.8 MB Kotatsu-Redo APK. This build includes both ARM ABIs and Roveli reader functionality; compressed content and measurement basis may differ.
- GitHub Android checks passed on final source commit `a0828604b2fff998ca76ab4ed89ff2d4bf9d4b5f` in [workflow run 14](https://github.com/idklevi/Roveli/actions/runs/47553842054).
- Manual content check on a disposable API 36 emulator imported four user-provided Stormlight EPUBs through a temporary read-only provider with per-URI grants. Roveli extracted metadata and covers; all four books appeared in History. History Compact, Details and Grid layouts were switched and captured. Details showed title and author; progress badges remained visible.
- Actual-content screenshots are delivered with the local build artifacts. They are not included in the public source archive because they show book cover artwork from personal test EPUBs. The public docs retain safe placeholder preview captures.

## Limits

- Emulator held four imported EPUBs, not manga or comic fixtures. One series collection and its single volume row were verified. Mixed-format content, Favourites, Search, Local and multi-book series ordering were not end-to-end exercised with imported files.
- The focused settings round-trip passed. Full content-and-files backup/restore remains unverified.
- No physical device or OEM launcher was used.
- Existing non-English translations were not revised; requested terminology corrections cover English resources only.
- This is source build 2068. It is not yet a signed or published APK. The existing Preview 2 download remains build 2067.

## Release configuration

Version name remains `1.0.0`; version code is `2068`. Application ID and ABI filters are unchanged. Release signing requires the owner-managed key and private password entry. Do not use the debug signer for distribution.
