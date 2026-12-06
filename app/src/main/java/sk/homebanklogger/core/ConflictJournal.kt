package sk.homebanklogger.core

import java.security.MessageDigest
import java.util.UUID

data class FileSnapshot(
    val uri: String,
    val byteCount: Long,
    val sha256: String,
)

object ConflictJournal {
    fun snapshot(uri: String, bytes: ByteArray): FileSnapshot =
        FileSnapshot(uri = uri, byteCount = bytes.size.toLong(), sha256 = sha256(bytes))

    fun createPending(transaction: Transaction): PendingChange =
        PendingChange(UUID.randomUUID().toString(), transaction)

    fun hasChanged(opened: FileSnapshot, current: FileSnapshot): Boolean =
        opened.byteCount != current.byteCount || opened.sha256 != current.sha256

    fun mergePendingAdditions(latest: HomeBankWallet, pending: List<PendingChange>): MergeResult {
        val existing = latest.transactions.map { it.signature() }.toHashSet()
        val added = mutableListOf<Transaction>()
        val skipped = mutableListOf<PendingChange>()
        pending.forEach { change ->
            if (existing.add(change.transaction.signature())) {
                added += HomeBankXml.addTransaction(latest, change.transaction)
            } else {
                skipped += change
            }
        }
        return MergeResult(added, skipped)
    }

    fun exportPendingQif(wallet: HomeBankWallet, pending: List<PendingChange>): String =
        QifExporter.exportTransactions(wallet, pending.map { it.transaction })

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}

data class MergeResult(
    val added: List<Transaction>,
    val skippedDuplicates: List<PendingChange>,
)
