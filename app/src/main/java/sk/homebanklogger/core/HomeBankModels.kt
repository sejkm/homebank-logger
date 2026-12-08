package sk.homebanklogger.core

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

object HomeBankFlags {
    const val AF_CLOSED = 1 shl 1
    const val AF_NOSUMMARY = 1 shl 4
    const val GF_HIDDEN = 1 shl 8

    const val OF_INCOME = 1 shl 1
    const val OF_INTXFER = 1 shl 3
    const val OF_ADVXFER = 1 shl 4
    const val OF_REMIND = 1 shl 5
    const val OF_SPLIT = 1 shl 8
    const val OF_ISIMPORT = 1 shl 9
    const val OF_ISPAST = 1 shl 10

    const val TXN_STATUS_NONE = 0
    const val TXN_STATUS_CLEARED = 1
    const val TXN_STATUS_RECONCILED = 2
    const val TXN_STATUS_VOID = 3

    const val PAYMODE_NONE = 0
    const val PAYMODE_CCARD = 1
    const val PAYMODE_CHECK = 2
    const val PAYMODE_CASH = 3
    const val PAYMODE_XFER = 4
    const val PAYMODE_DCARD = 6
    const val PAYMODE_REPEATPMT = 7
    const val PAYMODE_EPAYMENT = 8
    const val PAYMODE_DEPOSIT = 9
    const val PAYMODE_FEE = 10
    const val PAYMODE_DIRECTDEBIT = 11
    const val PAYMODE_MOBPHONE = 12

    const val TXN_MAX_SPLIT = 62
}

data class Currency(
    val key: Int,
    val iso: String,
    val symbol: String,
    val fractionDigits: Int,
    val rate: Double,
)

data class AccountGroup(
    val key: Int,
    val name: String,
)

data class Account(
    val key: Int,
    val name: String,
    val bankName: String,
    val groupKey: Int,
    val currencyKey: Int,
    val position: Int,
    val type: Int,
    val flags: Int,
    val initial: Double,
    val minimum: Double,
    val maximum: Double,
    val reconciledDate: Int,
    val balances: AccountBalances = AccountBalances(initial, initial, initial, initial),
) {
    val isClosed: Boolean get() = flags and HomeBankFlags.AF_CLOSED != 0
    val isHiddenFromSummary: Boolean get() = flags and HomeBankFlags.AF_NOSUMMARY != 0
}

data class AccountBalances(
    val reconciled: Double,
    val cleared: Double,
    val today: Double,
    val future: Double,
)

data class Payee(
    val key: Int,
    val name: String,
    val defaultCategoryKey: Int,
    val defaultPayMode: Int,
)

data class Category(
    val key: Int,
    val parentKey: Int,
    val name: String,
    val flags: Int,
    val fullName: String = name,
)

data class Tag(
    val key: Int,
    val name: String,
)

data class StoredFilterGroup(
    val option: Int = 0,
    val values: String = "",
) {
    val integerValues: Set<Int> by lazy { values.split(',').mapNotNull(String::toIntOrNull).toSet() }
    val booleanValues: List<Boolean> by lazy { values.split(',').map { it == "1" } }
    val amountValues: List<Double?> by lazy { values.split(',').map(String::toDoubleOrNull) }
    val textValues: List<String> by lazy { values.split('\u00a4', limit = 3) }
}

data class StoredFilter(
    val key: Int,
    val name: String,
    val account: StoredFilterGroup,
    val payee: StoredFilterGroup,
    val category: StoredFilterGroup,
    val tag: StoredFilterGroup,
    val text: StoredFilterGroup,
    val amount: StoredFilterGroup,
    val payMode: StoredFilterGroup,
    val status: StoredFilterGroup,
    val type: StoredFilterGroup,
)

data class SplitLine(
    val categoryKey: Int,
    val amount: Double,
    val memo: String,
    val tag: String = "",
)

data class Transaction(
    val dateJulian: Int,
    val amount: Double,
    val accountKey: Int,
    val destinationAccountKey: Int = 0,
    val payMode: Int = HomeBankFlags.PAYMODE_NONE,
    val groupFlag: Int = 0,
    val status: Int = HomeBankFlags.TXN_STATUS_NONE,
    val flags: Int = 0,
    val payeeKey: Int = 0,
    val categoryKey: Int = 0,
    val memo: String = "",
    val number: String = "",
    val tags: String = "",
    val transferKey: Int = 0,
    val transferAmount: Double? = null,
    val splits: List<SplitLine> = emptyList(),
    val ordinal: Int = -1,
    internal var sourceElement: Element? = null,
) {
    val localDate: LocalDate get() = HomeBankDate.fromJulianDay(dateJulian)
    val isIncome: Boolean get() = flags and HomeBankFlags.OF_INCOME != 0
    val isTransfer: Boolean get() = flags and HomeBankFlags.OF_INTXFER != 0
    val isSplit: Boolean get() = splits.isNotEmpty() || flags and HomeBankFlags.OF_SPLIT != 0

    fun signature(): String = listOf(
        dateJulian,
        amount,
        accountKey,
        destinationAccountKey,
        payMode,
        status,
        flags,
        payeeKey,
        categoryKey,
        memo,
        number,
        transferKey,
        splits.joinToString("~") { "${it.categoryKey}:${it.amount}:${it.memo}:${it.tag}" },
    ).joinToString("|")
}

data class PendingChange(
    val id: String,
    val transaction: Transaction,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

class HomeBankWallet(
    document: Document?,
    originalAccountFlags: Map<Int, String?>,
    val fileVersion: String,
    val dataVersion: Int,
    val title: String,
    val baseCurrencyKey: Int,
    val currencies: MutableList<Currency>,
    val groups: MutableList<AccountGroup>,
    val accounts: MutableList<Account>,
    val payees: MutableList<Payee>,
    val categories: MutableList<Category>,
    val tags: MutableList<Tag>,
    val filters: List<StoredFilter>,
    val transactions: MutableList<Transaction>,
) {
    private var backingDocument = document
    val document: Document get() = checkNotNull(backingDocument)
    var originalAccountFlags = originalAccountFlags
        private set
    val hasDocument: Boolean get() = backingDocument != null

    internal fun attachDocument(parsed: HomeBankWallet) {
        check(transactions.size == parsed.transactions.size)
        transactions.forEachIndexed { index, txn -> txn.sourceElement = parsed.transactions[index].sourceElement }
        originalAccountFlags = parsed.originalAccountFlags
        backingDocument = parsed.document
    }

    fun currency(key: Int): Currency? = currencies.firstOrNull { it.key == key }
    fun account(key: Int): Account? = accounts.firstOrNull { it.key == key }
    fun payee(key: Int): Payee? = payees.firstOrNull { it.key == key }
    fun category(key: Int): Category? = categories.firstOrNull { it.key == key }
    fun offeredCategories(): List<Category> {
        val hiddenKeys = categories.filter { it.flags and HomeBankFlags.GF_HIDDEN != 0 }
            .mapTo(mutableSetOf()) { it.key }
        return categories.filter { it.key !in hiddenKeys && it.parentKey !in hiddenKeys }
    }
    fun tag(key: Int): Tag? = tags.firstOrNull { it.key == key }

    fun amountInBase(value: Double, currencyKey: Int): Double {
        if (currencyKey == baseCurrencyKey) return value
        val sourceCurrency = currency(currencyKey) ?: return 0.0
        if (sourceCurrency.rate == 0.0) return 0.0
        return BigDecimal.valueOf(value / sourceCurrency.rate)
            .setScale(sourceCurrency.fractionDigits, RoundingMode.HALF_UP)
            .toDouble()
    }

    fun withRecomputedBalances(today: LocalDate = LocalDate.now()): HomeBankWallet {
        val todayJulian = HomeBankDate.toJulianDay(today)
        val byAccount = transactions.groupBy { it.accountKey }
        accounts.replaceAll { account ->
            var reconciled = account.initial
            var cleared = account.initial
            var todayBalance = account.initial
            var future = account.initial

            byAccount[account.key].orEmpty()
                .filter { HomeBankBalances.isBalanceable(it) }
                .forEach { txn ->
                    future += txn.amount
                    if (txn.dateJulian <= todayJulian) todayBalance += txn.amount
                    when (txn.status) {
                        HomeBankFlags.TXN_STATUS_CLEARED -> cleared += txn.amount
                        HomeBankFlags.TXN_STATUS_RECONCILED -> {
                            reconciled += txn.amount
                            cleared += txn.amount
                        }
                    }
                }

            account.copy(balances = AccountBalances(reconciled, cleared, todayBalance, future))
        }
        return this
    }
}
