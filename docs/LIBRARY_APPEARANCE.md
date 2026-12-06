# Library appearance

Roveli keeps the existing display-mode preferences for each list surface and shares one set of cover preferences across the common Library, Favourites, History, local-content, search and series renderers. Specialized lists keep their existing per-screen mode values so saved choices are preserved.

## Options

- **List mode** keeps the existing `list_mode_2` value and selects List, Detailed list or Grid for the shared Library appearance. Screens with their own existing list-mode control retain their current `list_mode_*` preference.
- **Grid size** keeps the existing `grid_size` value. It is shown only while Grid is selected.
- **Cover scaling** uses `library_cover_scale`: `FILL` (the backward-compatible default) crops to fill the cover area; `FIT` fits the full image without distorting its proportions.
- **Cover corners** uses `library_cover_corners`: `ORIGINAL` (the backward-compatible default), `SQUARE`, `ROUNDED` or `ROUND`.
- **Show titles below covers** uses `library_grid_titles`, default `true`; hiding visual titles does not remove the item’s accessible name.
- Existing quick filters, reading progress and list badges remain the single controls for those features.

The compact **Preview library appearance** dialog inflates the same List, Detailed list or Grid item layout used by the library. Its book artwork and metadata are safe sample placeholders.

## Visual verification

Screenshots below come from Roveli running on a disposable API 36 emulator. The preview uses the shared production list item layouts.

![Appearance settings in AMOLED mode](assets/appearance/settings-amoled-2068.png)

![Appearance preview in Grid, List and Detailed list modes](assets/appearance/appearance-comparison-2068.png)

![Grid with Fit scaling, rounded corners and titles hidden](assets/appearance/preview-grid-fit-rounded-no-title-2068.png)

The comparison sheet is assembled from the actual Grid, List and Detailed list preview screenshots. The settings and preview were also checked in light and AMOLED themes.

## Persistence and backups

The existing `AppSettings` shared preferences remain authoritative. Their keys are not renamed, and defaults preserve the previous appearance. `BackupRepository` serializes all app shared-preference values, so the three new keys travel in normal settings backups without changing backup format or restore coordination. Older backups omit the keys and resolve to the defaults above. No library database rows or reading records are changed.

The selected grid mode, cover scaling, corner style and title visibility survived a force-stop and process restart on the disposable emulator. A later manual check imported four user-provided EPUBs through a temporary read-only content provider that granted access per URI. Their metadata and covers appeared in History. Compact, Details and Grid were switched on that screen; Details showed title and author. One populated series card and its single volume row were also inspected. Comic/manga fixtures, a genuinely mixed-format library and multi-book series ordering remain unverified on-device.

The standard settings backup includes shared preferences through `BackupRepository`, so these keys are included without changing the backup format. `AppBackupAgentTest.backupAndRestoreLibraryAppearancePreferences` passed on API 36, restoring FIT scaling, ROUND corners and hidden titles through the user-backup `SETTINGS` section. Full content-and-files backup restore remains outside this focused test. Older backups omit the keys and use the documented defaults.
