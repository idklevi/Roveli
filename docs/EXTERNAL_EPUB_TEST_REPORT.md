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

## Production signing and upgrade

- Production APK certificate DN: `CN=cat, OU=cat, O=cat, L=cat, ST=cat, C=cat`.
- Certificate SHA-256: `CF:E6:F4:86:E7:1C:9C:FC:D6:DC:4D:2E:0A:BC:D7:18:8F:AB:E9:2E:6E:9E:8F:BD:FB:C2:F8:45:65:B6:74:F8`, matching production-signed build 2066.
- `apksigner verify` passed for APK v1/v2/v3. `zipalign -c -P 16 4` passed.
- Production-signed 2067 installed with `adb install -r` over production-signed 2066 on a fresh API 36 arm64 AVD. No uninstall or data clear.
- Before and after install, Room DB SHA-256 stayed `bfaef8fac18709034d1b023086575733ab2f5ba0628478989b5e704180ca2513`; app preferences SHA-256 stayed `95161a5bbef08823a6e73559be61438174917e3ffe21752173b2ae41569ac091`. A sentinel file in app storage also survived. This clean baseline had 0 manga and 0 history rows, so it proves package-manager data-directory retention, not migration of populated user records.
- Build 2067 launched after update without a fatal exception. The notification permission prompt appeared on first run.

Screenshots are in `artifacts/final/epub-open-2067/screenshots/` in the development workspace. They show Android's share chooser, a shared book in the reader, partial batch summary, invalid EPUB feedback, library entries and offline reading.

## Limits

- Production-signed APK was verified in the emulator. Populated library/reading-record migration and physical-device acceptance remain unverified.
- No physical device or OEM chooser was available. `Just once` / `Always` default-choice presentation depends on Android's resolver state; package resolution and the native share chooser were verified.
- Manual in-app EPUB import was not retested in this focused run. Existing import pipeline is reused without a second parser or storage path.
- Full instrumentation suite was not rerun. These results cover release unit tests, release lint and real emulator external-intent interactions.
