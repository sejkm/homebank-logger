package sk.homebanklogger.core

import sk.homebanklogger.receipt.ReceiptDraft
import sk.homebanklogger.receipt.ReceiptItem
import sk.homebanklogger.receipt.ReceiptSplitMode

data class CategoryInference(
    val categoryKey: Int,
    val conflicts: Set<Int> = emptySet(),
) {
    val hasConflict: Boolean get() = conflicts.size > 1
}

data class ReceiptSplitPlan(
    val lines: List<SplitLine>,
    val forcedMerge: Boolean,
    val warnings: List<String>,
)

object SplitGrouping {
    fun inferCategoryForItem(
        wallet: HomeBankWallet,
        payeeKey: Int,
        itemName: String,
    ): CategoryInference = inferCategoryForItem(wallet, payeeKey, itemName, offeredKeys(wallet))

    private fun offeredKeys(wallet: HomeBankWallet): Set<Int> =
        wallet.offeredCategories().mapNotNullTo(mutableSetOf()) { it.key.takeIf { key -> key != 0 } }

    private fun inferCategoryForItem(
        wallet: HomeBankWallet,
        payeeKey: Int,
        itemName: String,
        categoryKeys: Set<Int>,
    ): CategoryInference {
        if (payeeKey == 0 || itemName.isBlank()) return CategoryInference(0)
        val match = wallet.transactions
            .asSequence()
            .filter { it.payeeKey == payeeKey }
            .sortedWith(compareByDescending<Transaction> { it.dateJulian }.thenByDescending { it.ordinal })
            .mapNotNull { txn ->
                if (txn.splits.isEmpty()) {
                    txn.takeIf { it.categoryKey in categoryKeys && memoContainsExactItem(it.memo, itemName) }
                        ?.categoryKey
                } else {
                    txn.splits.firstOrNull {
                        it.categoryKey in categoryKeys && memoContainsExactItem(it.memo, itemName)
                    }?.categoryKey
                }
            }
            .firstOrNull()

        return CategoryInference(match ?: 0)
    }

    fun applyAutoCategories(
        wallet: HomeBankWallet,
        payeeKey: Int,
        items: List<ReceiptItem>,
    ): List<ReceiptItem> {
        val categoryKeys = offeredKeys(wallet)
        return items.map { item ->
            val inference = inferCategoryForItem(wallet, payeeKey, item.name, categoryKeys)
            item.copy(
                inferredCategoryKey = inference.categoryKey,
                categoryConflictKeys = inference.conflicts,
            )
        }
    }

    fun createPlan(
        draft: ReceiptDraft,
        items: List<ReceiptItem>,
        requestedMode: ReceiptSplitMode,
    ): ReceiptSplitPlan {
        val forcedMerge = items.size > HomeBankFlags.TXN_MAX_SPLIT
        val mode = if (forcedMerge) ReceiptSplitMode.MERGE_BY_CATEGORY else requestedMode
        val lines = when (mode) {
            ReceiptSplitMode.ITEM_LINES -> items.map {
                SplitLine(
                    categoryKey = it.inferredCategoryKey,
                    amount = -it.totalPrice,
                    memo = it.name,
                )
            }
            ReceiptSplitMode.MERGE_BY_CATEGORY -> mergeByCategory(items)
        }

        val warnings = buildList {
            if (forcedMerge) {
                add("Receipt has ${items.size} items, above HomeBank split limit ${HomeBankFlags.TXN_MAX_SPLIT}. Category merge is required.")
            }
            if (lines.size > HomeBankFlags.TXN_MAX_SPLIT) {
                add("Merged split still has ${lines.size} lines. Merge categories manually before saving.")
            }
        }
        return ReceiptSplitPlan(lines, forcedMerge, warnings)
    }

    fun mergeKnownCategories(lines: List<SplitLine>, categoryKeys: Set<Int>? = null): List<SplitLine> {
        val selected = categoryKeys?.filter { it != 0 }?.toSet()
        val grouped = lines.filter { it.categoryKey != 0 && (selected == null || it.categoryKey in selected) }
            .groupBy { it.categoryKey }
            .filter { (_, categoryLines) -> categoryLines.size > 1 }
            .map { (categoryKey, categoryLines) ->
                SplitLine(
                    categoryKey = categoryKey,
                    amount = categoryLines.sumOf { it.amount },
                    memo = mergedMemo(categoryLines.map { it.memo }),
                )
            }
        val mergedKeys = grouped.map { it.categoryKey }.toSet()
        val untouched = lines.filter { line ->
            line.categoryKey == 0 || line.categoryKey !in mergedKeys
        }
        return (grouped + untouched).sortedWith(compareBy<SplitLine> { it.categoryKey == 0 }.thenBy { it.categoryKey }.thenBy { it.memo })
    }

    fun sortByCategoryVolume(lines: List<SplitLine>): List<SplitLine> =
        lines.groupBy { it.categoryKey }
            .entries
            .sortedWith(
                compareByDescending<Map.Entry<Int, List<SplitLine>>> { it.key == 0 }
                    .thenBy { (_, categoryLines) -> categoryLines.sumOf { it.amount } },
            )
            .flatMap { (_, categoryLines) ->
                categoryLines.sortedBy { it.amount }
            }

    private fun mergeByCategory(items: List<ReceiptItem>): List<SplitLine> =
        items.groupBy { it.inferredCategoryKey }
            .map { (categoryKey, categoryItems) ->
                if (categoryKey == 0) {
                    categoryItems.map {
                        SplitLine(
                            categoryKey = 0,
                            amount = -it.totalPrice,
                            memo = it.name,
                        )
                    }
                } else {
                    listOf(
                        SplitLine(
                            categoryKey = categoryKey,
                            amount = -categoryItems.sumOf { it.totalPrice },
                            memo = mergedMemo(categoryItems.map { it.name }),
                        )
                    )
                }
            }
            .flatten()

    private fun mergedMemo(names: List<String>): String {
        val clean = names
            .flatMap { it.split(';') }
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return clean.joinToString("; ")
    }

    private fun memoContainsExactItem(memo: String, itemName: String): Boolean {
        if (memo == itemName) return true
        if (!memo.contains(';')) return false
        return memo.split(';').map { it.trim() }.any { it == itemName }
    }
}
