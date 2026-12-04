# Known issues

- Android background scheduling, battery restrictions and OEM policy can delay reminders. Verify secure lock-screen display on your device before relying on it for privacy.
- Restore recovery is not complete. Keep separate backups before changing installations. Tests for older database migrations need authentic historical Room schema fixtures that are currently absent.
- Android requires compatible signing certificates for an in-place update. Internal test builds and future production releases may use different certificates. Roveli 1.0.0 keeps the application ID used by the internal test builds. Android rejects an in-place update across the test and production certificates. Keep the existing installation and its data until a migration has been verified. The production APK can be installed on a clean device or Android profile.
- APK alignment checks alone do not establish runtime compatibility on every 16 KB page-size device.
