package sk.homebanklogger.receipt

import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class EkasaClient {
    fun fetchByReceiptId(receiptIdOrQrText: String): ReceiptDraft {
        val receiptId = parseReceiptIdOrNull(receiptIdOrQrText) ?: error("This QR code does not look like a Slovak eKasa receipt ID")
        val body = JSONObject().put("receiptId", receiptId).toString()
        val connection = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }
        OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body) }
        val responseText = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(responseText)
        if (root.optInt("returnValue", -1) != 0) {
            error("eKasa returned ${root.optInt("returnValue")}")
        }
        val receipt = root.optJSONObject("receipt") ?: error("Receipt was not found")
        return parseReceipt(receiptId, receipt)
    }

    private fun parseReceipt(receiptId: String, receipt: JSONObject): ReceiptDraft {
        val organization = receipt.optJSONObject("organization")
        val payeeName = organization?.optString("name").orEmpty().ifBlank {
            receipt.optString("organizationName", "Unknown payee")
        }
        val issuedAtText = receipt.optString("createDate").ifBlank { receipt.optString("issueDate") }
        val issuedAt = parseDate(issuedAtText)
        val total = receipt.optNullableDouble("totalPrice")
            ?: receipt.optNullableDouble("priceWithVat")
            ?: receipt.optNullableDouble("amount")
            ?: 0.0
        val receiptItems = buildList {
            val array = receipt.optJSONArray("items")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val price = item.optNullableDouble("price")
                        ?: item.optNullableDouble("priceWithVat")
                        ?: item.optNullableDouble("totalPrice")
                        ?: 0.0
                    add(
                        ReceiptItem(
                            name = item.optString("name"),
                            quantityText = item.optString("quantity"),
                            totalPrice = price,
                        )
                    )
                }
            }
        }
        val items = withCashRounding(receiptItems, total)
        return ReceiptDraft(receiptId, payeeName, issuedAt, total, items)
    }

    private fun withCashRounding(items: List<ReceiptItem>, total: Double): List<ReceiptItem> {
        val totalCents = kotlin.math.round(total * 100).toLong()
        val itemCents = items.sumOf { kotlin.math.round(it.totalPrice * 100).toLong() }
        val roundingCents = totalCents - itemCents
        val isFiveCentTotal = totalCents % 5L == 0L
        if (!isFiveCentTotal || kotlin.math.abs(roundingCents) !in 1L..2L) return items

        return items + ReceiptItem(
            name = "Zaokrúhlenie",
            totalPrice = roundingCents / 100.0,
        )
    }

    private fun parseDate(value: String): LocalDateTime =
        runCatching { LocalDateTime.parse(value, DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss", Locale.ROOT)) }
            .getOrElse { LocalDateTime.now() }

    private fun JSONObject.optNullableDouble(name: String): Double? =
        if (has(name) && !isNull(name)) optDouble(name) else null

    companion object {
        private const val API_URL = "https://ekasa.financnasprava.sk/mdu/api/v1/opd/receipt/find"
        private val RECEIPT_ID_PATTERN = Regex("""^[A-Za-z0-9][A-Za-z0-9_-]{15,79}$""")

        fun parseReceiptIdOrNull(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return null
            val candidates = buildList {
                Regex("""[?&](?:receiptId|id|doklad|documentId)=([^&#]+)""", RegexOption.IGNORE_CASE)
                    .findAll(trimmed)
                    .forEach { add(decode(it.groupValues[1])) }
                add(trimmed.substringAfterLast('/').substringBefore('?').substringBefore('#'))
                add(trimmed)
            }
            return candidates
                .map { it.trim() }
                .map { it.removePrefix("receiptId=").trim() }
                .firstOrNull { RECEIPT_ID_PATTERN.matches(it) }
        }

        private fun decode(value: String): String =
            runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }
}
