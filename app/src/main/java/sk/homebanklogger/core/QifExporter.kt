package sk.homebanklogger.core

import java.time.format.DateTimeFormatter

object QifExporter {
    private val qifDate = DateTimeFormatter.ofPattern("MM/dd/yyyy")

    fun exportTransactions(wallet: HomeBankWallet, transactions: List<Transaction>): String {
        val out = StringBuilder("!Type:Bank\n")
        transactions.forEach { txn ->
            out.append('D').append(txn.localDate.format(qifDate)).append('\n')
            out.append('T').append(formatAmount(txn.amount)).append('\n')
            txn.number.takeIf { it.isNotBlank() }?.let { out.append('N').append(escapeLine(it)).append('\n') }
            wallet.payee(txn.payeeKey)?.name?.takeIf { it.isNotBlank() }?.let { out.append('P').append(escapeLine(it)).append('\n') }
            txn.memo.takeIf { it.isNotBlank() }?.let { out.append('M').append(escapeLine(it)).append('\n') }
            qifCategory(wallet, txn)?.let { out.append('L').append(escapeLine(it)).append('\n') }

            txn.splits.forEach { split ->
                out.append('S').append(escapeLine(wallet.category(split.categoryKey)?.fullName.orEmpty())).append('\n')
                split.memo.takeIf { it.isNotBlank() }?.let { out.append('E').append(escapeLine(it)).append('\n') }
                out.append('$').append(formatAmount(split.amount)).append('\n')
            }
            out.append("^\n")
        }
        return out.toString()
    }

    private fun qifCategory(wallet: HomeBankWallet, txn: Transaction): String? {
        if (txn.isTransfer) {
            val target = wallet.account(txn.destinationAccountKey)?.name ?: return null
            return "[$target]"
        }
        if (txn.splits.isNotEmpty()) return null
        return wallet.category(txn.categoryKey)?.fullName
    }

    private fun escapeLine(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ')

    private fun formatAmount(value: Double): String =
        "%.2f".format(java.util.Locale.US, value)
}
