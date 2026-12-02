# Build Roveli

Use JDK 17, Android SDK Platform 37.0 and Build Tools 35.0.0. Point `JAVA_HOME` to the JDK and `ANDROID_HOME` to your Android SDK, or configure the SDK in your local Android Studio setup. Gradle resolves dependencies through the repositories in `settings.gradle`.

```sh
./gradlew :app:assembleDebug
./gradlew :app:testReleaseUnitTest :app:lintRelease
```

Debug output is under `app/build/outputs/apk/debug/`. To limit memory pressure, add `--max-workers=1 -Pkotlin.daemon.jvmargs=-Xmx4g` locally. If dependency resolution fails, check the SDK path and access to the configured Maven repositories. See [known issues](KNOWN_ISSUES.md) for historical migration fixtures.

For a release build, explicitly set the intended version and version code. Use `-ProveliProductionSigning` and configure `ROVELI_KEYSTORE_PATH`, `ROVELI_KEYSTORE_PASSWORD`, `ROVELI_KEY_ALIAS` and `ROVELI_KEY_PASSWORD` in the build environment. Missing values fail the build. Keep signing materials outside the checkout. The `kotatsuLocalSigning` flag is for local test candidates only.

See [owner-controlled production signing](SIGNING.md) for key storage, backups, verification and release steps.
