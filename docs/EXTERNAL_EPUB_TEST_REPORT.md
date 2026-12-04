# External EPUB integration — build 2067

## Build

- App ID: `io.github.kotatsuredo.lnreader`
- Version: `1.0.0` (`2067`)
- Minimum/target SDK: 23 / 37
- Release build: `assembleRelease testReleaseUnitTest lintRelease` succeeded.
- Release unit tests: 486 passed, 0 failed, 2 skipped across 47 suites.
- Release lint: 0 errors, 575 warnings.
- Release APK: 22,985,190 bytes; `zipalign -c -P 16 4` passed.
- Test installation used a disposable emulator signing key. This is not a production-signed APK.

## Emulator acceptance

Tested on disposable `StableMigration36` (API 36, arm64 emulator), package installed with `adb install -r`. Existing local test data remained present after the 2066-to-2067 test-signer upgrade.

- PackageManager resolved Roveli's exported EPUB activity for `ACTION_VIEW` + `application/epub+zip`, and for `ACTION_SEND` / `ACTION_SEND_MULTIPLE` with that MIME type.
- `ACTION_VIEW` from a separate test content provider imported an EPUB and opened the EPUB reader.
- `application/octet-stream` `ACTION_VIEW` with an `.epub` URI matched the narrow extension fallback. Other arbitrary octet-stream files were not registered.
- `ACTION_SEND` opened Android's native share chooser. Selecting Roveli imported the file and opened its reader.
- `ACTION_SEND_MULTIPLE` imported two valid EPUBs, skipped one invalid archive, and showed `Files imported or already available: 2. Files skipped: 1.`
- Invalid EPUB input showed a readable error dialog; app process remained alive.
- Repeated imports of identical bytes kept one content-hash-keyed stored file and did not add another matching reading record. Room retained the existing 14.75% position. A different EPUB with the same display filename and title remained a separate content identity.
- After disabling the disposable source-provider app, the imported 601.4 kB book remained in Roveli's library and opened from managed storage.
- Force-stopping Roveli and opening another EPUB launched a cold reader successfully.
- Reader remained readable after an emulator orientation setting change. The emulator stayed in portrait; this does not prove external-import activity recreation during an active copy.

Screenshots are in `artifacts/final/epub-open-2067/screenshots/` in the development workspace. They show Android's share chooser, a shared book in the reader, partial batch summary, invalid EPUB feedback, library entries and offline reading.

## Limits

- Production certificate signing was not performed here because its password must be entered privately by the key owner. The emulator test certificate cannot update a production-signed installation.
- No physical device or OEM chooser was available. `Just once` / `Always` default-choice presentation depends on Android's resolver state; package resolution and the native share chooser were verified.
- Manual in-app EPUB import was not retested in this focused run. Existing import pipeline is reused without a second parser or storage path.
- Full instrumentation suite was not rerun. These results cover release unit tests, release lint and real emulator external-intent interactions.
