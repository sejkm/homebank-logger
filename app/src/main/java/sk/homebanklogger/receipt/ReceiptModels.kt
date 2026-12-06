package sk.homebanklogger.receipt

import java.time.LocalDateTime

data class ReceiptItem(
    val name: String,
    val quantityText: String = "",
    val totalPrice: Double,
    val inferredCategoryKey: Int = 0,
    val categoryConflictKeys: Set<Int> = emptySet(),
)

data class ReceiptDraft(
    val receiptId: String,
    val payeeName: String,
    val issuedAt: LocalDateTime,
    val totalAmount: Double,
    val items: List<ReceiptItem>,
)

enum class ReceiptSplitMode {
    ITEM_LINES,
    MERGE_BY_CATEGORY,
}
