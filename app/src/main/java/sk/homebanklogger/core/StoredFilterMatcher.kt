package sk.homebanklogger.core

import java.util.Locale

object StoredFilterMatcher {
    fun matches(wallet: HomeBankWallet, filter: StoredFilter, txn: Transaction): Boolean =
        matchesTransactionFields(wallet, filter, txn) && matchesCategory(filter.category, txn)

    fun matchesTransactionFields(wallet: HomeBankWallet, filter: StoredFilter, txn: Transaction): Boolean =
        matchesKeys(filter.account, txn.accountKey) &&
            matchesKeys(filter.payee, txn.payeeKey) &&
            matchesTags(wallet, filter.tag, txn.tags) &&
            matchesType(filter.type, txn) &&
            matchesStatus(filter.status, txn.status) &&
            (txn.isTransfer || matchesValue(filter.payMode, txn.payMode)) &&
            matchesAmount(filter.amount, txn.amount) &&
            matchesText(filter.text, txn)

    fun matchesCategory(filter: StoredFilter, categoryKey: Int): Boolean =
        filter.category.option == 0 || applyOption(filter.category, categoryKey in filter.category.intValues())

    private fun matchesKeys(group: StoredFilterGroup, value: Int): Boolean =
        group.option == 0 || applyOption(group, value in group.intValues())

    private fun matchesCategory(group: StoredFilterGroup, txn: Transaction): Boolean {
        if (group.option == 0) return true
        val selected = group.intValues()
        if (txn.splits.isEmpty()) return applyOption(group, txn.categoryKey in selected)
        return txn.splits.any { applyOption(group, it.categoryKey in selected) }
    }

    private fun matchesTags(
        wallet: HomeBankWallet,
        group: StoredFilterGroup,
        rawTags: String,
    ): Boolean {
        if (group.option == 0) return true
        val selectedNames = group.intValues().mapNotNull { wallet.tag(it)?.name }.toSet()
        val transactionTags = rawTags.split(Regex("[,;\\s]+"))
            .filter(String::isNotBlank)
            .toSet()
        val found = if (transactionTags.isEmpty()) 0 in group.intValues()
        else transactionTags.any { tag -> selectedNames.any { it.equals(tag, ignoreCase = true) } }
        return applyOption(group, found)
    }

    private fun matchesType(group: StoredFilterGroup, txn: Transaction): Boolean {
        if (group.option == 0) return true
        val values = group.boolValues(4)
        val normal = if (txn.isIncome) values[1] else values[0]
        val transfer = txn.isTransfer && if (txn.isIncome) values[3] else values[2]
        return applyOption(group, normal || transfer)
    }

    private fun matchesStatus(group: StoredFilterGroup, status: Int): Boolean {
        if (group.option == 0) return true
        val values = group.boolValues(3)
        val found = when (status) {
            HomeBankFlags.TXN_STATUS_NONE -> values[0]
            HomeBankFlags.TXN_STATUS_CLEARED -> values[1]
            HomeBankFlags.TXN_STATUS_RECONCILED -> values[2]
            else -> false
        }
        return applyOption(group, found)
    }

    private fun matchesValue(group: StoredFilterGroup, value: Int): Boolean =
        applyOption(group, value in group.intValues())

    private fun matchesAmount(group: StoredFilterGroup, amount: Double): Boolean {
        if (group.option == 0) return true
        val values = group.amountValues
        val min = values.getOrNull(0) ?: Double.NEGATIVE_INFINITY
        val max = values.getOrNull(1) ?: Double.POSITIVE_INFINITY
        return applyOption(group, amount in min..max)
    }

    private fun matchesText(group: StoredFilterGroup, txn: Transaction): Boolean {
        if (group.option == 0) return true
        val values = group.textValues
        val exact = values.getOrNull(0) == "1"
        val memo = values.getOrNull(1).orEmpty()
        val number = values.getOrNull(2).orEmpty()
        val numberMatches = number.isEmpty() || contains(txn.number, number, exact)
        val memoMatches = memo.isEmpty() || contains(txn.memo, memo, exact) ||
            txn.splits.any { contains(it.memo, memo, exact) }
        return applyOption(group, numberMatches && memoMatches)
    }

    private fun contains(haystack: String, needle: String, exact: Boolean): Boolean =
        if (exact) haystack.contains(needle)
        else haystack.lowercase(Locale.ROOT).contains(needle.lowercase(Locale.ROOT))

    private fun applyOption(group: StoredFilterGroup, found: Boolean): Boolean = when (group.option) {
        1 -> found
        2 -> !found
        else -> true
    }

    private fun StoredFilterGroup.intValues(): Set<Int> =
        integerValues

    private fun StoredFilterGroup.boolValues(size: Int): List<Boolean> =
        booleanValues.let { parsed ->
            List(size) { parsed.getOrElse(it) { false } }
        }
}
