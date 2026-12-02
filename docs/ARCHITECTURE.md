# Architecture

Roveli is a native Kotlin Android application. Activities and fragments provide reader, library, settings, and statistics screens. The EPUB reader uses a WebView with reader scripts for searching, Line Guide and passage positioning. The comic reader uses the native chapter and page pipeline.

Room stores local index records, history, bookmarks and statistics. EPUB files and covers are managed separately on device. EPUB positions combine chapter, viewport information and a semantic locator in reader preferences. Series metadata and volume ordering use a separate SQLite store.

Reading Companion combines saved progress, timed sessions, pace samples and achievement events. WorkManager schedules periodic reminders and recaps plus unique snooze work. Android notification channels and private notification payloads distinguish delivery and lock-screen behavior.
