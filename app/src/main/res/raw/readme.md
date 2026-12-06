# Homebank Logger

Homebank Logger is a lightweight Android companion for HomeBank `.xhb` files.

It is not a mobile replacement for HomeBank. The goal is narrower: quickly record, review, and correct transactions on a phone, then keep using the desktop HomeBank application for full accounting work.

## Intended Workflow

Grant `Sync folder access` to the folder directly containing your `.xhb` file, then open the individual file. Logger remembers its name and looks it up again after Syncthing replaces it. Existing installations can grant folder access in Settings. Select the containing folder itself, not its parent; Android may restrict selection of storage roots and the Downloads root. If the file is temporarily missing during synchronization, retry after synchronization finishes. External-change checks still apply before saving.

1. Keep your `.xhb` file in a folder synchronized by Syncthing, Proton Drive, Nextcloud, FolderSync, or a similar tool.
2. Open that `.xhb` file in Homebank Logger through Android's file picker.
3. Let the app remember the selected file for future launches.
4. Add or edit lightweight transaction entries on the phone.
5. Save the file and let your sync tool copy it back to the computer.
6. Continue detailed work in desktop HomeBank.

The `.xhb` file is not encrypted by HomeBank or by this app. Homebank Logger can optionally require biometric/device unlock before showing the file, but this is only an app privacy guard, not file encryption.

Avoid editing the same `.xhb` file on desktop and phone at the same time. If the source file changed after Homebank Logger opened it, the app blocks silent overwrite and offers conflict handling.

## Current MVP

- Opens one HomeBank `.xhb` file through Android Storage Access Framework.
- Remembers and reopens the last selected `.xhb` file while Android still grants access.
- Shows account `Today` balances by default, with optional `Reconciled`, `Cleared`, and `Future` detail columns.
- Opens all transactions or one account's transactions.
- Filters transactions by full text with a short typing delay and by an immediate optional `yyyy-mm-dd` date range.
- Provides a persistent day/night display mode.
- Reports Expense, Income, and Total by expandable category hierarchy with a persistent date range and optional transfer inclusion.
- Can sort the transaction table by columns and choose visible columns.
- Adds, edits, deletes, inherits, and reorders transactions where compatible with HomeBank behavior.
- Adds transfer pairs with linked `kxfer` and opposite account entries; transfers do not offer splits.
- Supports split transactions up to HomeBank's `62` line limit.
- Uses editable full-text autocomplete fields for accounts, payees, categories, memo, and tags.
- Blocks silent save if the source file changed since opening.
- Can merge pending additions into the latest file.
- Can export pending additions as QIF for manual HomeBank import.
- Offers `Save as...` recovery if the original Android document URI is unavailable.
- Can require biometric/device unlock before displaying the file, with a configurable unlock validity period (5 minutes by default).
- Keeps unsaved changes in an internal recovery copy and offers to restore or discard them after an interrupted session.
- Marks the Save icon with a green dot when the file is saved and a red dot while changes are pending.

## Features Added Beyond Desktop HomeBank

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
- Lightweight conflict recovery aimed at synced files, including pending-addition merge, QIF export, and `Save as...` fallback.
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
