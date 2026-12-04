# Backup and migration

Open **Settings → Backup and restore** and create a **Full backup**. Include EPUBs, manga and comics, and covers when offered. Store a copy outside app-private storage and keep a second copy. A metadata-only backup cannot restore the reading files. Copy separately managed EPUBs, manga and comics, and reconnect their folders on the destination.

Internal builds use an Android test certificate. A production APK with a different certificate cannot update the internal installation in place. Keep the original installation intact. Before changing your phone, install the approved production APK on a separate test device or emulator and restore the backup there. Confirm exact resume position, library files, bookmarks, favourites, series order, custom metadata and covers, statistics and reader settings. Reauthenticate connected services separately. Retain the original files and backup even after these checks.

Restore can write to several independent stores. A failed or canceled restore can leave partial state. Restore into a disposable destination first and keep the original installation until the release owner confirms migration acceptance.
