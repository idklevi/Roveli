# Production signing

The internal APK uses the Android Debug certificate. The production key must be owner-controlled and approved before creation. Never use the test key for distribution or upload private key material alongside a release.

## Owner setup

After approving the public package ID and signing plan, create the key on a trusted machine. Place it outside every checkout. The following command prompts for a password and does not put it in shell history:

```sh
umask 077
mkdir -p "$HOME/.local/share/roveli-signing"
keytool -genkeypair -v \
  -keystore "$HOME/.local/share/roveli-signing/roveli-release.p12" \
  -storetype PKCS12 -alias roveli-release \
  -keyalg RSA -keysize 4096 -validity 10000
```

Keep the strong passphrase in an owner-controlled password manager. Maintain two encrypted offline copies in separate locations. Test recovery by opening one copy and comparing its public certificate fingerprint to the original. Keep the backup passphrase separately. If you self-distribute and lose the key, existing installations cannot accept ordinary updates signed by a new key.

## Release procedure

1. Check out the exact audited release commit. Use a clean build environment without development overrides or unrelated credentials. Set `ROVELI_KEYSTORE_PATH` and `ROVELI_KEY_ALIAS`. Load `ROVELI_KEYSTORE_PASSWORD` and `ROVELI_KEY_PASSWORD` from a password manager into the temporary build environment. For this PKCS12 setup, use the same password for both values. Avoid command-line arguments, shell tracing and persistent plaintext config.
2. Use an explicit version name and increasing version code. Run the release build with `-ProveliProductionSigning`, for example:
   ```sh
   ./gradlew :app:assembleRelease -ProveliProductionSigning \
     -ProveliVersionName="$VERSION_NAME" -ProveliVersionCode="$VERSION_CODE"
   ```
   This configuration fails if required credentials are missing. The production configuration reads credentials from the environment and rejects the standard debug key name and alias. The separate `kotatsuLocalSigning` switch selects a debug key and must never be used for a public APK.
3. Run `apksigner verify --verbose --print-certs` on the APK. Match the public SHA-256 fingerprint to the approved release fingerprint. Verify the application ID, version, supported ABIs and alignment. Install the exact signed artifact on a fresh emulator and verify in-place upgrade from a prior release signed by that identity when one exists.
4. Archive the matching source commit, compute SHA-256 checksums and record the source-to-binary mapping. Keep the expected release asset name consistent with the in-app updater. Clear the signing variables from the temporary shell.
5. Prefer local owner signing. If a later owner decision authorizes GitHub signing, use a protected release environment with required reviewers. Limit it to a manually requested, reviewed release commit. Store the encrypted keystore and password separately as environment secrets. Materialize the keystore with restricted permissions under runner temporary storage, delete it after the job, and verify the fingerprint before exposing artifacts. Pull request workflows should never receive these secrets. Base64 alone does not encrypt a keystore.

See [Android app signing](https://developer.android.com/studio/publish/app-signing) and [apksigner](https://developer.android.com/tools/apksigner).
