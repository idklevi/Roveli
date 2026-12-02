# Known issues

- Android background scheduling, battery restrictions and OEM policy can delay reminders. Verify secure lock-screen display on your device before relying on it for privacy.
- Restore recovery is not complete. Keep separate backups before changing installations. Tests for older database migrations need authentic historical Room schema fixtures that are currently absent.
- Android requires compatible signing certificates for an in-place update. Internal test builds and future production releases may use different certificates. The production preview uses the same application ID as internal build 2063. Its different signer prevents an ordinary in-place update from 2063. Keep the existing installation and its data until a migration has been verified. The preview can be installed on a clean device or Android profile.
- APK alignment checks alone do not establish runtime compatibility on every 16 KB page-size device.
