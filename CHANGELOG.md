# Unreleased — Build 2069

- Extend Library appearance preferences to shared book, comic and manga lists.
- Add cover Fit/Fill scaling, four corner styles and optional grid titles, with backward-compatible defaults.
- Add a live preview using the shared library item layouts and reuse progress and badge preferences.
- Apply the selected list mode and cover styling to series collections and their books.
- Add progress and accessible item names to compact list rows.
- Correct inherited appearance labels and clarify saved books and comics terminology.
- Use neutral default appearance labels where older locale overrides still described the library as manga-only.
- Add screenshots and notes for the new appearance options in [Library appearance](docs/LIBRARY_APPEARANCE.md).

## Roveli 1.0.0 Preview 2 — Build 2067

- Open EPUB files in Roveli from Android’s Open with chooser.
- Share one EPUB to open it directly or share multiple EPUBs to import them and review the result.
- Open existing copies at the saved position using content identity.
- Update from production-signed Preview 1 in place. The signing certificate is unchanged.

# Roveli 1.0.0

Roveli brings your personal EPUB and comic library, reader customization and reading insights together in one Android app.

- **Branding:** restored the original green monster and its monochrome artwork in build 2065.
- **Reading:** resume at your saved passage or page, use bookmarks and chapter navigation, and customize EPUB appearance and Line Guide.
- **Library:** import local books and comics, edit metadata and organize series in reading order.
- **Insights:** review reading time and activity, and track goals and streaks.
- **Reading Companion:** choose progress reminders, milestones, recaps and series continuation, with quiet hours, snooze and lock-screen privacy controls.

The published preview uses version 1.0.0, build 2067. See the [build guide](docs/BUILDING.md) and [known issues](docs/KNOWN_ISSUES.md) for compatibility and signing details.

The preview uses the same application ID as the internal test APK. Existing test installs cannot update in place across the signing change. Keep the test installation and its data until migration is verified.
