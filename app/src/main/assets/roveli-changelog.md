# Roveli 1.1.2 — Build 2073

## Improved

- Long books open much faster. Roveli used to read the whole book before showing the page; now it shows the page first and remembers what it learned.
- The app does less work and uses less memory when it starts, most noticeably with a large library.

## Fixed

- The Changelog page under Settings, About was stuck on version 1.0.0. It now shows the notes for every version.

## Roveli 1.1.1 — Build 2072

## Fixed

- The app no longer closes when Android shuts down the page view to free memory. The book reopens at the same place.
- Some books showed blank chapters because of the way their pages were written. They now show their text.
- Books that are not saved as UTF-8 showed wrong characters in place of accents and quotation marks.
- A book with very deeply nested pages could close the app while it was being added.
- When a chapter cannot be shown, the reader says so and keeps your saved place.
- If the phone's speech engine stops or updates while reading aloud, playback pauses and tells you. Press play to carry on; restarting Roveli is no longer needed.
- The main screen no longer redraws constantly while nothing is moving, which used battery.

## Roveli 1.1.0 — Build 2071

## New

- Highlight passages in an EPUB in four colors and add notes. Select text to highlight it, and tap a highlight to change or delete it. "Highlights and notes" in the reader menu lists them all, jumps to any of them and shares them as text. Highlights are included in backups.
- Read aloud keeps going with the screen off or while you use another app. Pause, skip or stop it from the notification, the lock screen or a new bar in the reader.
- The paragraph being read is marked on the page. To start somewhere else, select text and choose "Read from here".
- Read aloud pauses for calls and when headphones are unplugged.

## Fixed

- In paged reading, footnotes, search results and changes to the text settings could leave you on the wrong page.

## Changed

- Updated the comic sources. Sources that only offer text are left out because the comic reader cannot show them.

## Known limits

- On devices with an Android System WebView older than version 105, highlights are saved and listed but not colored on the page.

## Roveli 1.0.1 — Build 2070

## New

- Search the whole book from the reader menu. Results show each chapter with its number of matches.
- Web links in a book now ask before opening in your browser.
- Text size, line height and padding changes show on the page while you make them. The settings sheet opens at half height and no longer dims the page.
- An "Auto" page color follows the app theme, and the selected color is clearly marked.
- Library cover, corner, title and layout options apply across books, comics and series. See [Library appearance](docs/LIBRARY_APPEARANCE.md).

## Fixed

- Footnotes and cross-references open at the right passage instead of the chapter's last position. Back returns to where you were.
- The sleep timer now stops reading aloud. Before, it restarted at every paragraph.
- Read aloud no longer repeats quoted passages, skips repeated lines, or keeps reading the previous chapter after you change chapters.
- Holding a volume button to scroll no longer changes the media volume.
- Paged reading stops on whole pages, supports edge taps, moves to the next chapter after the last page and shows search matches.
- The chapter name in the reader's top bar is no longer cut off, and search text no longer overlaps the page.
- A damaged backup is rejected before it changes your library, and two restores can no longer run at once.

## Changed

- Backups no longer restore your community identity. Set it up again after restoring on a new device.
- Releases now use a version and file name that the in-app update check can find. Versions before 1.0.1 need this update installed from the release page or the in-app prompt.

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

See the [build guide](docs/BUILDING.md) and [known issues](docs/KNOWN_ISSUES.md) for compatibility and signing details.

The preview uses the same application ID as the internal test APK. Existing test installs cannot update in place across the signing change. Keep the test installation and its data until migration is verified.
