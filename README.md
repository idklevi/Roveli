<h1 align="center"><img src="docs/readme/b/hero.webp" width="100%" alt="Roveli. The monster that keeps your place. A phone stands in a night sea like a lighthouse, with Roveli’s green monster on top shining a beam across the water."></h1>

<p align="center">
  <b>EPUBs and comics on one shelf, open at the line where you stopped.</b><br>
  Free and open source, for Android 6.0 and up.
</p>

<p align="center">
  <a href="https://github.com/idklevi/Roveli/releases/latest"><img src="docs/readme/shared/download.webp" width="240" alt="Download Roveli for Android"></a>
</p>

<p align="center">
  <a href="#keep-your-place">Watch it work</a> ·
  <a href="docs/FEATURES.md">All features</a> ·
  <a href="#install">Install</a> ·
  <a href="CHANGELOG.md">What’s new</a>
</p>

<br>

You put the phone down in the middle of a sentence. The bus came, or you fell asleep. Two days later the app has forgotten, and you're thumbing through a chapter looking for something you half remember.

Roveli was built so that stops happening, whether you were reading a novel or a comic.

<br>

<a id="keep-your-place"></a>
<img src="docs/readme/b/scene-place.webp" width="100%" alt="Recording: a novel is open partway through a chapter. The app is closed and stopped, then reopened. Tapping Continue returns to the same line. Text reads: Close it. Kill it. Same line.">

Roveli stores the passage itself, so changing the font doesn't lose it either. The recording above includes a force stop, which is the rudest thing you can do to an Android app.

<br>

<img src="docs/readme/b/scene-highlight.webp" width="100%" alt="Recording: a sentence is selected and highlighted, changed to green, and given the note “Then who lit the lamp?” Text reads: Argue with your books.">

Four colors, and a note on any highlight. **Highlights and notes** lists them for the whole book, takes you back to any of them, and shares them as text. They're included in backups.

<br>

<img src="docs/readme/b/scene-comic.webp" width="100%" alt="Recording: a short comic starring the Roveli monster is opened and swiped through page by page. Text reads: Comics get the same treatment.">

CBZ and ZIP archives sit beside your novels, with the same history and bookmarks. Read them page by page in either direction, or as one long scroll.

<br>

<img src="docs/readme/b/scene-guide.webp" width="100%" alt="Recording: Line Guide moves down a page, keeping one line dark while the rest is faded. Text reads: One line at a time.">

If your eyes slide off the page, Line Guide gives them somewhere to land. OpenDyslexic is one of nine built-in typefaces.

<br>

<img src="docs/readme/b/scene-listen.webp" width="100%" alt="Recording: Roveli reads a chapter aloud and marks each paragraph as it goes. Text reads: Rest your eyes, not the story.">

Control it from the lock screen. It pauses for calls and when headphones come out, and a sleep timer stops it for you.

<br>

<img src="docs/readme/b/scene-series.webp" width="100%" alt="The four volumes of The Tidemark Letters in order, in Roveli’s dark theme. Text reads: Finish one. The next one’s already there.">

If an EPUB says which series it belongs to, Roveli uses that. If it's wrong or missing, you can sort the volumes yourself.

<br>

## Same page, your light

<img src="docs/readme/shared/page-colors.webp" width="100%" alt="One page of text shown in strips of white, sepia, mint, dark and AMOLED black, with the same sentences running through all five">

That's one real page, sliced across five of the page colors. Size, spacing, margins and alignment change live while you watch.

<br>

## Also aboard

| | |
|---|---|
| **Search the whole book** | Results come back by chapter, with the matching line. |
| **Footnotes that return** | Follow a note, press Back, and you're where you were. |
| **Reading Companion** | Optional reminders, goals, streaks and a weekly recap, with quiet hours. |
| **Incognito** | Read something without it touching your history or statistics. |
| **Free ebook catalogs** | Browse Project Gutenberg, Standard Ebooks and the Internet Archive from inside the app. |
| **Open with, Share to** | Send EPUBs to Roveli from your files or any other app. |

The [screenshot gallery](docs/SCREENSHOTS.md) shows more, and the [feature list](docs/FEATURES.md) has the rest.

## Install

1. Get the APK from the [latest release](https://github.com/idklevi/Roveli/releases/latest).
2. Open it and allow the install if Android asks.
3. Open an EPUB from your files and choose **Roveli**. [Getting started](docs/GETTING_STARTED.md) covers comics and folders.

| Works on | |
|---|---|
| Android | 6.0 (API 23) or newer |
| Processors | ARM64 and ARMv7 |
| Updating | Installs over earlier public releases and keeps your library |

Check the [known issues](docs/KNOWN_ISSUES.md) before you move an existing library, and [make a backup](docs/BACKUP_AND_MIGRATION.md).

## What leaves your phone

Your library, progress, highlights and statistics don't. There are no ads or analytics. Update checks and optional online features contact the services they need, all listed in [Privacy](docs/PRIVACY.md).

## Build it

Kotlin, Material 3, Room and Coil, with a WebView for EPUB pages and a native reader for comics. You'll need JDK 17 and the Android SDK.

```sh
git clone https://github.com/idklevi/Roveli.git
cd Roveli
./gradlew :app:assembleDebug
```

[Build guide](docs/BUILDING.md) · [Architecture](docs/ARCHITECTURE.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Issues](https://github.com/idklevi/Roveli/issues)

## Credits

Roveli is built on [Kotatsu](https://github.com/KotatsuApp/Kotatsu) and [Kotatsu-Redo](https://github.com/Kotatsu-Redo/Kotatsu-Redo). [LNReader](https://github.com/lnreader/lnreader) shaped its EPUB library. See the full [credits and notices](THIRD_PARTY_NOTICES.md).

Released under [GPL-3.0](LICENSE). *The Tidemark Letters* and the comic in these recordings are original [demo content](docs/DEMO_CONTENT_CREDITS.md).
