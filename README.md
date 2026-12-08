# Homebank Logger

Homebank Logger is a lightweight Android companion for [HomeBank](https://www.gethomebank.org/) `.xhb` files.

[Source on GitHub](https://github.com/sejkm/homebank-logger) · [APK downloads](https://github.com/sejkm/homebank-logger/releases)

It is not a mobile replacement for HomeBank. The goal is narrower: quickly record, review, and correct transactions on a phone, then keep using the desktop HomeBank application for full accounting work.

Package/application id: `sk.homebanklogger`

Independent companion app, not an official HomeBank release. Try it with a copy of your accounting file first.

## Intended Workflow

Grant `Sync folder access` to the folder directly containing your `.xhb` file, then open the individual file. Logger remembers its name and looks it up again after Syncthing replaces it. Existing installations can grant folder access in Settings. Select the containing folder itself, not its parent; Android may restrict selection of storage roots and the Downloads root. If the file is temporarily missing during synchronization, retry after synchronization finishes. External-change checks still apply before saving.

1. Keep your `.xhb` file in a folder synchronized by [Syncthing](https://syncthing.net/) on desktop and [Syncthing-Fork](https://github.com/researchxxl/syncthing-android) ([Android downloads](https://github.com/researchxxl/syncthing-android/releases)) on Android, or use Proton Drive, Nextcloud, FolderSync, or a similar tool.
2. Open that `.xhb` file in Homebank Logger through Android's file picker.
3. Let the app remember the selected file for future launches.
4. Add or edit lightweight transaction entries on the phone.
5. Save the file and let your sync tool copy it back to the computer.
6. Continue detailed work in desktop HomeBank.

The `.xhb` file is not encrypted by HomeBank or by this app. Homebank Logger can optionally require biometric/device unlock before showing the file, but this is only an app privacy guard, not file encryption.

Avoid editing the same `.xhb` file on desktop and phone at the same time. If the source file changed after Homebank Logger opened it, the app warns like desktop HomeBank and lets you cancel or save anyway.

## Features

- Opens one HomeBank `.xhb` file through Android Storage Access Framework.
- Remembers and reopens the last selected `.xhb` file while Android still grants access.
- Uses a local preview cache for unchanged files while preparing XML for editing in the background. The cache is not encrypted.
- Shows the currently opened file name on the accounts screen.
- Shows account `Today` balances by default, with optional `Reconciled`, `Cleared`, and `Future` detail columns.
- Can show/hide inactive accounts, group by type/group/institution, show totals, and expand/collapse account groups.
- Opens all transactions or one account's transactions.
- Filters transactions by full text with a short typing delay and by an immediate optional `yyyy-mm-dd` date range.
- Provides a persistent day/night display mode.
- Reports Expense, Income, and Total by expandable category hierarchy with a persistent date range and optional transfer inclusion.
- Can sort the transaction table by columns and choose visible columns.
- Adds, edits, deletes, inherits, and reorders transactions where compatible with HomeBank behavior.
- Adds transfer pairs with linked `kxfer` and opposite account entries; transfers do not offer splits.
- Preserves payee, category, memo, number, status, reminder flag, and tags where HomeBank file fields support them.
- Supports split transactions up to HomeBank's `62` line limit.
- Supports split add/edit/delete/reorder, unassigned remainder display, and category merge.
- Keeps split selection through bulk edits and sorting; merged rows inherit selection from their source rows.
- Uses editable full-text autocomplete fields for accounts, payees, categories, memo, and tags.
- Offers settings for visible payment modes and autocomplete history lookback.
- Blocks silent save if the source file changed since opening and asks whether to `Save Anyway`.
- Can export pending additions as QIF for manual HomeBank import from save recovery.
- If Android loses write permission, asks you to select the same `.xhb` file again and then saves into it.
- Can require biometric/device unlock before displaying the file, with a configurable unlock validity period (5 minutes by default).
- Writes an internal recovery copy in the background and offers to restore or discard it after interruption. If Android stops the app before a write finishes, only the last completed recovery copy is available.
- Reuses the completed recovery XML when saving the same state, including directly after restoring it.
- The Save dot is green when saved, red when changes are pending, and blinks red while writing the main file. You can browse and filter while saving; changes to the accounting file are temporarily blocked.
- Omits hidden categories and children of hidden categories from transaction and receipt suggestions without changing existing entries.

## Features Added Beyond Desktop HomeBank

These are the main features Homebank Logger intentionally adds on top of original HomeBank:

- Android-first transaction logging for moments when the desktop computer is not available.
- Opening and saving a real HomeBank `.xhb` file directly from user-selected Android storage.
- Workflow designed for Syncthing or similar file synchronization.
- Camera QR scan for Slovak eKasa receipts.
- In-scanner flashlight control for reading receipts in low light.
- Manual eKasa receipt id entry and fetch from the public receipt-check service.
- Receipt-to-split conversion where each receipt item becomes a split memo.
- Automatic `Zaokrúhlenie` split when Slovak five-cent cash rounding makes the receipt total differ from its item sum.
- Automatic category inference from the newest historical transaction with the same payee and matching item memo.
- Category merge for receipt splits, including forced merge when HomeBank's `62` split-line limit would be exceeded.
- Merge-by-category memo that keeps item names in a semicolon-separated list.
- Multi-select split editing for assigning one category to several split lines at once.
- Optional split-tag workflow: because HomeBank does not store tags on split lines, tagged split parts are saved as separate compatible transactions.
- HomeBank-style conflict warning for synced files, plus a same-file write-access recovery when Android requires the document to be selected again.
- Optional app-level biometric/device unlock guard.
- Crash/process-kill recovery for changes not yet written to the selected `.xhb` file.
- Inline amount calculation with standard math precedence.
- Pull-to-refresh for reloading an externally synchronized file when there are no local unsaved changes.
- Persistent category statistics with multi-currency conversion into the HomeBank base currency.
- A manually controlled dark gray night mode independent of the Android system theme.

## Compatibility Notes

- HomeBank's split limit is `62` lines. Homebank Logger will not save a transaction with more lines.
- HomeBank does not support a transaction with exactly one split. Homebank Logger requires either no split lines or at least two.
- HomeBank does not store tags on individual split lines. Homebank Logger converts tagged split parts into separate transactions so the resulting `.xhb` remains compatible.
- Transfers are saved as paired HomeBank transfer entries and do not allow splits.
- The app includes a basic category report but does not reproduce every desktop HomeBank report, budget, filter, or preference.

## Build

Use JDK 17 or newer, Android SDK Platform 35, and Gradle 8.13. Set `ANDROID_HOME` to your SDK directory or open the project in Android Studio. Build the debug APK from the project root:

```powershell
gradle :app:assembleDebug
```

Built APK:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Notes

Camera QR scanning uses ZXing Android Embedded. The scanned value is validated as an eKasa receipt id before calling the public receipt endpoint, so a non-receipt QR can be rejected and the other code can be tried.

## License

Homebank Logger is licensed under GPL-2.0-or-later. See [COPYING](COPYING). Dependencies retain their own licenses.

## Credits

- The interface icons were created for Homebank Logger.
- The app icon is adapted from the HomeBank app icon by Nathan M. Willard, distributed in HomeBank 5.10.2 as `pixmaps/homebank.svg`. The upstream SVG marks the artwork as GPL 2.0. Homebank Logger is an independent companion and is not endorsed by HomeBank.
