# Third-party notices

- [Kotatsu](https://github.com/KotatsuApp/Kotatsu) and [Kotatsu-Redo](https://github.com/Kotatsu-Redo/Kotatsu-Redo) provide the native Android foundation. Preserve upstream GPL notices and copyright headers.
- [LNReader](https://github.com/lnreader/lnreader), published under the [MIT license upstream](docs/licenses/LNReader-upstream-MIT.txt), informed the EPUB and library integration. The supplied LNReader 2.1.4 integration archive carries the same MIT notice (Copyright 2021 Rajarshee Chatterjee). The Android adapter is written in Kotlin and incorporates reading and data format behavior. The LNReader JavaScript application is not bundled.
- The parser dependency and its runtime bundle are distinct from the app's local reader. The pinned [parser source revision](https://github.com/clquwu/kotatsu-parsers-redo/tree/3432a85ac02ce99824cf841aca40bfd3af78ed3f) carries [GPL version 3](docs/licenses/kotatsu-parsers-redo-GPL-3.0.txt). The separately downloaded runtime bundle has its own provenance.
- [Reader font attribution](app/src/main/assets/fonts/ATTRIBUTION.md) lists copyright and licenses declared by the bundled binaries, including Apache 2.0 for these revisions of Noto Sans and Open Sans. License texts ship alongside the fonts. All nine font binaries match the supplied LNReader 2.1.4 integration archive byte for byte.

## Other bundled dependencies

- AndroidX, Android Material Components, Kotlin, coroutines, OkHttp, Okio, Coil, Hilt, and ACRA retain their Apache 2.0 notices. The [Apache license text](app/src/main/assets/fonts/Apache-2.0.txt) is bundled.
- Native image support includes libavif revision `841110fd` and JPEG XL Coder 2.6.1. Their [libavif license and component notices](docs/licenses/libavif-1.3.0-841110fd.txt) and [JPEG XL Coder notices](docs/licenses/jxl-coder-2.6.1.md) are retained.
- [Conscrypt 2.8.0](docs/licenses/conscrypt-2.8.0.txt), [Sentry Java 8.16.0](docs/licenses/sentry-java-8.16.0.txt), and [Disk LRU Cache 1.5](docs/licenses/disk-lru-cache-1.5.txt) retain their upstream notices.
- CommonMark and SLF4J retain [CommonMark’s BSD notice](docs/licenses/commonmark-0.13.0.txt) and [SLF4J’s MIT notice](docs/licenses/slf4j-api-2.0.16.txt).
- [WorkInspector](https://github.com/Koitharu/WorkInspector/tree/1.2) and the pinned parser library use GPLv3. The project build files and Gradle version catalog specify the dependency inputs.

Original replacement artwork is described in [artwork provenance](docs/ARTWORK.md). No demonstration EPUB or commercial book assets are shipped.

The [resolved release dependencies](docs/RELEASE_DEPENDENCIES.md) list the package and version inputs for the preview.
