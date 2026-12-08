package sk.homebanklogger.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.LocalDate

/** Disposable, private cache. Bump VERSION when the binary layout or XML interpretation changes. */
internal object WalletPreviewCache {
    private const val VERSION = 1

    fun write(out: DataOutputStream, source: FileSnapshot, wallet: HomeBankWallet, accounts: List<Account>) = with(out) {
        writeInt(VERSION)
        text(source.sha256)
        writeLong(source.byteCount)
        text(wallet.fileVersion)
        writeInt(wallet.dataVersion)
        text(wallet.title)
        writeInt(wallet.baseCurrencyKey)
        list(wallet.currencies) { currency(it) }
        list(wallet.groups) { accountGroup(it) }
        list(accounts) { account(it) }
        list(wallet.payees) { payee(it) }
        list(wallet.categories) { category(it) }
        list(wallet.tags) { tag(it) }
        list(wallet.filters) { storedFilter(it) }
        list(wallet.transactions) { transaction(it) }
    }

    fun read(input: DataInputStream, source: FileSnapshot, today: LocalDate = LocalDate.now()): HomeBankWallet? {
        return with(input) {
            if (readInt() != VERSION || text() != source.sha256 || readLong() != source.byteCount) return null
            HomeBankWallet(
                document = null,
                originalAccountFlags = emptyMap(),
                fileVersion = text(),
                dataVersion = readInt(),
                title = text(),
                baseCurrencyKey = readInt(),
                currencies = list { currency() },
                groups = list { accountGroup() },
                accounts = list { account() },
                payees = list { payee() },
                categories = list { category() },
                tags = list { tag() },
                filters = list { storedFilter() },
                transactions = list { transaction() },
            ).withRecomputedBalances(today)
        }
    }

    private fun DataOutputStream.text(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.text(): String {
        val size = readInt()
        check(size in 0..(16 * 1024 * 1024))
        return ByteArray(size).also { readFully(it) }.toString(Charsets.UTF_8)
    }

    private fun <T> DataOutputStream.list(values: List<T>, write: (T) -> Unit) {
        writeInt(values.size)
        values.forEach(write)
    }

    private fun <T> DataInputStream.list(read: () -> T): MutableList<T> {
        val size = readInt()
        check(size in 0..1_000_000)
        return MutableList(size) { read() }
    }

    private fun DataOutputStream.optionalDouble(value: Double?) {
        writeBoolean(value != null)
        if (value != null) writeDouble(value)
    }

    private fun DataInputStream.optionalDouble(): Double? = if (readBoolean()) readDouble() else null

    private fun DataOutputStream.splits(values: List<SplitLine>) = list(values) { splitLine(it) }

    private fun DataOutputStream.currency(value: Currency) {
        writeInt(value.key)
        text(value.iso)
        text(value.symbol)
        writeInt(value.fractionDigits)
        writeDouble(value.rate)
    }

    private fun DataInputStream.currency() = Currency(
        key = readInt(),
        iso = text(),
        symbol = text(),
        fractionDigits = readInt(),
        rate = readDouble(),
    )

    private fun DataOutputStream.accountGroup(value: AccountGroup) {
        writeInt(value.key)
        text(value.name)
    }

    private fun DataInputStream.accountGroup() = AccountGroup(
        key = readInt(),
        name = text(),
    )

    private fun DataOutputStream.account(value: Account) {
        writeInt(value.key)
        text(value.name)
        text(value.bankName)
        writeInt(value.groupKey)
        writeInt(value.currencyKey)
        writeInt(value.position)
        writeInt(value.type)
        writeInt(value.flags)
        writeDouble(value.initial)
        writeDouble(value.minimum)
        writeDouble(value.maximum)
        writeInt(value.reconciledDate)
    }

    private fun DataInputStream.account() = Account(
        key = readInt(),
        name = text(),
        bankName = text(),
        groupKey = readInt(),
        currencyKey = readInt(),
        position = readInt(),
        type = readInt(),
        flags = readInt(),
        initial = readDouble(),
        minimum = readDouble(),
        maximum = readDouble(),
        reconciledDate = readInt(),
    )

    private fun DataOutputStream.payee(value: Payee) {
        writeInt(value.key)
        text(value.name)
        writeInt(value.defaultCategoryKey)
        writeInt(value.defaultPayMode)
    }

    private fun DataInputStream.payee() = Payee(
        key = readInt(),
        name = text(),
        defaultCategoryKey = readInt(),
        defaultPayMode = readInt(),
    )

    private fun DataOutputStream.category(value: Category) {
        writeInt(value.key)
        writeInt(value.parentKey)
        text(value.name)
        writeInt(value.flags)
        text(value.fullName)
    }

    private fun DataInputStream.category() = Category(
        key = readInt(),
        parentKey = readInt(),
        name = text(),
        flags = readInt(),
        fullName = text(),
    )

    private fun DataOutputStream.tag(value: Tag) {
        writeInt(value.key)
        text(value.name)
    }

    private fun DataInputStream.tag() = Tag(
        key = readInt(),
        name = text(),
    )

    private fun DataOutputStream.storedFilterGroup(value: StoredFilterGroup) {
        writeInt(value.option)
        text(value.values)
    }

    private fun DataInputStream.storedFilterGroup() = StoredFilterGroup(
        option = readInt(),
        values = text(),
    )

    private fun DataOutputStream.storedFilter(value: StoredFilter) {
        writeInt(value.key)
        text(value.name)
        storedFilterGroup(value.account)
        storedFilterGroup(value.payee)
        storedFilterGroup(value.category)
        storedFilterGroup(value.tag)
        storedFilterGroup(value.text)
        storedFilterGroup(value.amount)
        storedFilterGroup(value.payMode)
        storedFilterGroup(value.status)
        storedFilterGroup(value.type)
    }

    private fun DataInputStream.storedFilter() = StoredFilter(
        key = readInt(),
        name = text(),
        account = storedFilterGroup(),
        payee = storedFilterGroup(),
        category = storedFilterGroup(),
        tag = storedFilterGroup(),
        text = storedFilterGroup(),
        amount = storedFilterGroup(),
        payMode = storedFilterGroup(),
        status = storedFilterGroup(),
        type = storedFilterGroup(),
    )

    private fun DataOutputStream.splitLine(value: SplitLine) {
        writeInt(value.categoryKey)
        writeDouble(value.amount)
        text(value.memo)
        text(value.tag)
    }

    private fun DataInputStream.splitLine() = SplitLine(
        categoryKey = readInt(),
        amount = readDouble(),
        memo = text(),
        tag = text(),
    )

    private fun DataOutputStream.transaction(value: Transaction) {
        writeInt(value.dateJulian)
        writeDouble(value.amount)
        writeInt(value.accountKey)
        writeInt(value.destinationAccountKey)
        writeInt(value.payMode)
        writeInt(value.groupFlag)
        writeInt(value.status)
        writeInt(value.flags)
        writeInt(value.payeeKey)
        writeInt(value.categoryKey)
        text(value.memo)
        text(value.number)
        text(value.tags)
        writeInt(value.transferKey)
        optionalDouble(value.transferAmount)
        splits(value.splits)
        writeInt(value.ordinal)
    }

    private fun DataInputStream.transaction() = Transaction(
        dateJulian = readInt(),
        amount = readDouble(),
        accountKey = readInt(),
        destinationAccountKey = readInt(),
        payMode = readInt(),
        groupFlag = readInt(),
        status = readInt(),
        flags = readInt(),
        payeeKey = readInt(),
        categoryKey = readInt(),
        memo = text(),
        number = text(),
        tags = text(),
        transferKey = readInt(),
        transferAmount = optionalDouble(),
        splits = list { splitLine() },
        ordinal = readInt(),
    )
}
