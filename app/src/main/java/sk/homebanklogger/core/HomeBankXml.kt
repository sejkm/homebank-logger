package sk.homebanklogger.core

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.StringReader
import java.io.StringWriter
import java.time.LocalDate
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.xml.sax.InputSource

object HomeBankXml {
    fun parse(xml: String, today: LocalDate = LocalDate.now()): HomeBankWallet {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isIgnoringComments = false
        factory.isNamespaceAware = false
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val root = document.documentElement
        val sections = mutableMapOf<String, MutableList<Element>>()
        var child = root.firstChild
        while (child != null) {
            if (child is Element) sections.getOrPut(child.tagName) { mutableListOf() }.add(child)
            child = child.nextSibling
        }
        fun entries(name: String): List<Element> = sections[name].orEmpty()
        val accountElements = entries("account")

        val props = entries("properties").firstOrNull()
        val rawCategories = entries("cat").map { element ->
            Category(
                key = element.intAttr("key"),
                parentKey = element.intAttr("parent"),
                flags = element.intAttr("flags"),
                name = element.attr("name"),
            )
        }
        val categoriesByKey = rawCategories.associateBy { it.key }
        val categories = rawCategories.map { category ->
            category.copy(fullName = categoryFullName(category, categoriesByKey))
        }.toMutableList()

        val wallet = HomeBankWallet(
            document = document,
            originalAccountFlags = accountElements.associate { element ->
                element.intAttr("key") to element.getAttribute("flags").takeIf { element.hasAttribute("flags") }
            },
            fileVersion = root.attr("v"),
            dataVersion = root.intAttr("d"),
            title = props?.attr("title").orEmpty(),
            baseCurrencyKey = props?.intAttr("curr") ?: 0,
            currencies = entries("cur").map { element ->
                Currency(
                    key = element.intAttr("key"),
                    iso = element.attr("iso"),
                    symbol = element.attr("symb"),
                    fractionDigits = element.intAttr("frac", 2),
                    rate = element.doubleAttr("rate"),
                )
            }.toMutableList(),
            groups = entries("grp").map { element ->
                AccountGroup(
                    key = element.intAttr("key"),
                    name = element.attr("name"),
                )
            }.toMutableList(),
            accounts = accountElements.map { element ->
                Account(
                    key = element.intAttr("key"),
                    name = element.attr("name"),
                    bankName = element.attr("bankname"),
                    groupKey = element.intAttr("grp"),
                    currencyKey = element.intAttr("curr"),
                    position = element.intAttr("pos"),
                    type = element.intAttr("type"),
                    flags = element.intAttr("flags"),
                    initial = element.doubleAttr("initial"),
                    minimum = element.doubleAttr("minimum"),
                    maximum = element.doubleAttr("maximum"),
                    reconciledDate = element.intAttr("rdate"),
                )
            }.toMutableList(),
            payees = entries("pay").map { element ->
                Payee(
                    key = element.intAttr("key"),
                    name = element.attr("name"),
                    defaultCategoryKey = element.intAttr("category"),
                    defaultPayMode = element.intAttr("paymode"),
                )
            }.toMutableList(),
            categories = categories,
            tags = entries("tag").map { element ->
                Tag(element.intAttr("key"), element.attr("name"))
            }.toMutableList(),
            filters = entries("flt").mapNotNull(::parseStoredFilter),
            transactions = entries("ope").mapIndexed { index, element ->
                parseTransaction(element, index)
            }.toMutableList(),
        )
        return wallet.withRecomputedBalances(today)
    }

    private fun parseStoredFilter(element: Element): StoredFilter? {
        val key = element.intAttr("key")
        val name = element.attr("name").trim()
        if (key == 0 || name.isEmpty()) return null
        return StoredFilter(
            key = key,
            name = name,
            account = element.filterGroup("acc"),
            payee = element.filterGroup("pay"),
            category = element.filterGroup("cat"),
            tag = element.filterGroup("tag"),
            text = element.filterGroup("txt"),
            amount = element.filterGroup("amt"),
            payMode = element.filterGroup("mod"),
            status = element.filterGroup("sta"),
            type = element.filterGroup("typ"),
        )
    }

    fun serialize(wallet: HomeBankWallet): String {
        restoreOriginalAccountFlags(wallet)
        return serialize(wallet.document)
    }

    fun recoverySnapshot(wallet: HomeBankWallet): Document {
        restoreOriginalAccountFlags(wallet)
        val copy = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        var node = wallet.document.firstChild
        while (node != null) {
            copy.appendChild(copy.importNode(node, true))
            node = node.nextSibling
        }
        return copy
    }

    fun serialize(document: Document): String {
        val transformer = TransformerFactory.newInstance().newTransformer()
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        transformer.setOutputProperty(OutputKeys.INDENT, "yes")
        transformer.setOutputProperty(OutputKeys.METHOD, "xml")
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
        val writer = StringWriter()
        transformer.transform(DOMSource(document), StreamResult(writer))
        val root = document.documentElement
        val xml = writer.toString()
        val start = xml.indexOf("<${root.tagName}")
        check(start >= 0) { "Missing wallet root element" }
        val end = xml.indexOf('>', start)
        check(end >= 0) { "Missing wallet root opening tag" }
        // HomeBank reads v and d by scanning the first 50 bytes, before parsing XML.
        val opening = buildString {
            append('<').append(root.tagName)
            (0 until root.attributes.length).map { root.attributes.item(it) }
                .sortedWith(compareBy({ when (it.nodeName) { "v" -> 0; "d" -> 1; else -> 2 } }, { it.nodeName }))
                .forEach { attribute ->
                    append(' ').append(attribute.nodeName).append("=\"")
                        .append(escapeAttribute(attribute.nodeValue)).append('"')
                }
            if (xml[end - 1] == '/') append('/')
            append('>')
        }
        return "<?xml version=\"1.0\"?>\n" + xml.substring(0, start) + opening + xml.substring(end + 1)
    }

    private fun escapeAttribute(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        .replace("\r", "&#13;").replace("\n", "&#10;").replace("\t", "&#9;")

    fun stateFingerprint(wallet: HomeBankWallet): String {
        restoreOriginalAccountFlags(wallet)
        return stateFingerprint(wallet.document)
    }

    fun stateFingerprint(document: Document): String =
        buildString { appendCanonical(document.documentElement, HashMap()) }

    private fun StringBuilder.appendCanonical(element: Element, numericValues: MutableMap<String, String>) {
        append('<').append(element.tagName)
        val attributes = element.attributes
        (0 until attributes.length)
            .map { attributes.item(it) }
            .sortedBy { it.nodeName }
            .forEach { attribute ->
                append('|').append(attribute.nodeName).append('=')
                    .append(canonicalAttributeValue(attribute.nodeName, attribute.nodeValue, numericValues))
            }
        append('>')
        // Traverse sibling links without indexed DOM collection lookups.
        var child = element.firstChild
        while (child != null) {
            if (child is Element) appendCanonical(child, numericValues)
            child = child.nextSibling
        }
        append("</").append(element.tagName).append('>')
    }

    private fun canonicalAttributeValue(name: String, value: String, numericValues: MutableMap<String, String>): String {
        if (name in TEXT_ATTRIBUTES) return value
        if (name == "samt") {
            return value.split("||").joinToString("||") { part ->
                canonicalNumber(part, numericValues)
            }
        }
        return canonicalNumber(value, numericValues)
    }

    private fun canonicalNumber(value: String, numericValues: MutableMap<String, String>): String =
        numericValues.getOrPut(value) {
            value.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: value
        }

    private fun restoreOriginalAccountFlags(wallet: HomeBankWallet) {
        wallet.document.elements("account").forEach { element ->
            val key = element.intAttr("key")
            if (!wallet.originalAccountFlags.containsKey(key)) return@forEach
            val original = wallet.originalAccountFlags[key]
            if (original == null) element.removeAttribute("flags")
            else element.setAttribute("flags", original)
        }
    }

    fun addTransaction(wallet: HomeBankWallet, transaction: Transaction): Transaction {
        val element = wallet.document.createElement("ope")
        writeTransactionAttributes(element, transaction)
        wallet.document.documentElement.appendChild(element)
        val nextOrdinal = (wallet.transactions.maxOfOrNull { it.ordinal } ?: -1) + 1
        val stored = parseTransaction(element, nextOrdinal)
        wallet.transactions.add(stored)
        return stored
    }

    fun ensurePayee(wallet: HomeBankWallet, name: String): Payee? {
        val normalized = name.trim()
        if (normalized.isBlank()) return null
        wallet.payees.firstOrNull { it.name.equals(normalized, ignoreCase = true) }?.let { return it }
        val key = (wallet.payees.maxOfOrNull { it.key } ?: 0) + 1
        val element = wallet.document.createElement("pay")
        element.setInt("key", key)
        element.setText("name", normalized)
        wallet.document.documentElement.appendChild(element)
        val payee = Payee(key, normalized, defaultCategoryKey = 0, defaultPayMode = HomeBankFlags.PAYMODE_NONE)
        wallet.payees += payee
        return payee
    }

    fun ensureCategory(wallet: HomeBankWallet, fullName: String): Category? {
        val normalized = fullName.trim()
        if (normalized.isBlank()) return null
        wallet.categories.firstOrNull { it.fullName.equals(normalized, ignoreCase = true) }?.let { return it }
        val parts = normalized.split(':').map { it.trim() }.filter { it.isNotBlank() }
        if (parts.isEmpty()) return null

        var parentKey = 0
        if (parts.size > 1) {
            val parentName = parts.first()
            val parent = wallet.categories.firstOrNull { it.parentKey == 0 && it.name.equals(parentName, ignoreCase = true) }
                ?: appendCategory(wallet, parentName, 0)
            parentKey = parent.key
        }
        val leafName = parts.last()
        return appendCategory(wallet, leafName, parentKey)
    }

    private fun appendCategory(wallet: HomeBankWallet, name: String, parentKey: Int): Category {
        val key = (wallet.categories.maxOfOrNull { it.key } ?: 0) + 1
        val element = wallet.document.createElement("cat")
        element.setInt("key", key)
        element.setText("name", name)
        element.setInt("parent", parentKey)
        wallet.document.documentElement.appendChild(element)
        val parentName = wallet.category(parentKey)?.name
        val category = Category(
            key = key,
            parentKey = parentKey,
            name = name,
            flags = 0,
            fullName = if (parentName.isNullOrBlank()) name else "$parentName:$name",
        )
        wallet.categories += category
        return category
    }

    fun updateTransaction(wallet: HomeBankWallet, old: Transaction, newValue: Transaction): Transaction {
        val element = old.sourceElement ?: error("Transaction was not loaded from this wallet")
        writeTransactionAttributes(element, newValue)
        val stored = parseTransaction(element, old.ordinal)
        val index = wallet.transactions.indexOfFirst { it.ordinal == old.ordinal }
        if (index >= 0) wallet.transactions[index] = stored
        return stored
    }

    fun deleteTransaction(wallet: HomeBankWallet, transaction: Transaction) {
        val element = transaction.sourceElement ?: return
        element.parentNode?.removeChild(element)
        wallet.transactions.removeAll { it.ordinal == transaction.ordinal }
    }

    fun moveTransactionInAccount(wallet: HomeBankWallet, transaction: Transaction, direction: Int): Transaction? {
        val ordered = wallet.transactions
            .filter { it.accountKey == transaction.accountKey && it.dateJulian == transaction.dateJulian }
            .sortedByDescending { it.ordinal }
        val index = ordered.indexOfFirst { it.ordinal == transaction.ordinal }
        if (index < 0) return null
        val target = ordered.getOrNull(index + direction) ?: return null
        val source = transaction.sourceElement ?: return null
        val targetElement = target.sourceElement ?: return null
        val parent = source.parentNode ?: return null
        if (targetElement.parentNode !== parent) return null
        parent.removeChild(source)
        if (direction < 0) parent.insertBefore(source, targetElement.nextSibling)
        else parent.insertBefore(source, targetElement)
        reloadTransactions(wallet)
        return wallet.transactions.firstOrNull { it.sourceElement === source }
    }

    fun addTransferPair(
        wallet: HomeBankWallet,
        fromAccountKey: Int,
        toAccountKey: Int,
        amount: Double,
        date: LocalDate,
        memo: String,
        number: String = "",
        status: Int = HomeBankFlags.TXN_STATUS_NONE,
        payMode: Int = HomeBankFlags.PAYMODE_NONE,
        payeeKey: Int = 0,
        categoryKey: Int = 0,
        extraFlags: Int = 0,
        tags: String = "",
    ): Pair<Transaction, Transaction> {
        val key = nextTransferKey(wallet)
        val julian = HomeBankDate.toJulianDay(date)
        val out = Transaction(
            dateJulian = julian,
            amount = -kotlin.math.abs(amount),
            accountKey = fromAccountKey,
            destinationAccountKey = toAccountKey,
            payMode = payMode,
            status = status,
            flags = HomeBankFlags.OF_INTXFER or extraFlags,
            payeeKey = payeeKey,
            categoryKey = categoryKey,
            memo = memo,
            number = number,
            tags = tags,
            transferKey = key,
        )
        val incoming = Transaction(
            dateJulian = julian,
            amount = kotlin.math.abs(amount),
            accountKey = toAccountKey,
            destinationAccountKey = fromAccountKey,
            payMode = payMode,
            status = status,
            flags = HomeBankFlags.OF_INTXFER or HomeBankFlags.OF_INCOME or extraFlags,
            payeeKey = payeeKey,
            categoryKey = categoryKey,
            memo = memo,
            number = number,
            tags = tags,
            transferKey = key,
        )
        return addTransaction(wallet, out) to addTransaction(wallet, incoming)
    }

    fun nextTransferKey(wallet: HomeBankWallet): Int =
        (wallet.transactions.maxOfOrNull { it.transferKey } ?: 0) + 1

    private fun reloadTransactions(wallet: HomeBankWallet) {
        wallet.transactions.clear()
        wallet.transactions.addAll(wallet.document.elements("ope").mapIndexed { index, element ->
            parseTransaction(element, index)
        })
    }

    private fun parseTransaction(element: Element, index: Int): Transaction =
        Transaction(
            dateJulian = element.intAttr("date"),
            amount = element.doubleAttr("amount"),
            accountKey = element.intAttr("account"),
            destinationAccountKey = element.intAttr("dst_account"),
            payMode = element.intAttr("paymode"),
            groupFlag = element.intAttr("grpflg"),
            status = element.intAttr("st"),
            flags = element.intAttr("flags"),
            payeeKey = element.intAttr("payee"),
            categoryKey = element.intAttr("category"),
            memo = element.attr("wording"),
            number = element.attr("info"),
            tags = element.attr("tags"),
            transferKey = element.intAttr("kxfer"),
            transferAmount = element.optionalDoubleAttr("damt"),
            splits = parseSplits(element.attr("scat"), element.attr("samt"), element.attr("smem")),
            ordinal = index,
            sourceElement = element,
        )

    private fun parseSplits(cats: String, amounts: String, memos: String): List<SplitLine> {
        if (cats.isBlank() && amounts.isBlank() && memos.isBlank()) return emptyList()
        val catParts = cats.split("||")
        val amountParts = amounts.split("||")
        val memoParts = memos.split("||")
        if (catParts.size != amountParts.size || amountParts.size != memoParts.size) return emptyList()
        return amountParts.indices.map { i ->
            SplitLine(
                categoryKey = catParts[i].toIntOrNull() ?: 0,
                amount = amountParts[i].toDoubleOrNull() ?: 0.0,
                memo = memoParts[i],
            )
        }
    }

    private fun writeTransactionAttributes(element: Element, txn: Transaction) {
        while (element.attributes.length > 0) {
            element.removeAttributeNode(element.attributes.item(0) as org.w3c.dom.Attr)
        }
        element.setInt("date", txn.dateJulian)
        element.setAmount("amount", txn.amount)
        element.setInt("account", txn.accountKey)
        element.setAmount("damt", txn.transferAmount, omitNull = true)
        element.setInt("dst_account", txn.destinationAccountKey)
        element.setInt("paymode", txn.payMode)
        element.setInt("grpflg", txn.groupFlag)
        element.setInt("st", txn.status)
        val flags = if (txn.splits.isNotEmpty()) txn.flags or HomeBankFlags.OF_SPLIT else txn.flags
        element.setInt("flags", flags)
        element.setInt("payee", txn.payeeKey)
        element.setInt("category", if (txn.splits.isNotEmpty()) 0 else txn.categoryKey)
        element.setText("wording", txn.memo)
        element.setText("info", txn.number)
        element.setText("tags", txn.tags)
        element.setInt("kxfer", txn.transferKey)

        if (txn.splits.isNotEmpty()) {
            element.setAttribute("scat", txn.splits.joinToString("||") { it.categoryKey.toString() })
            element.setAttribute("samt", txn.splits.joinToString("||") { formatAmount(it.amount) })
            element.setAttribute("smem", txn.splits.joinToString("||") { it.memo })
        }
    }

    private fun categoryFullName(category: Category, byKey: Map<Int, Category>): String {
        val parent = byKey[category.parentKey] ?: return category.name
        return "${parent.name}:${category.name}"
    }

    private fun Document.elements(name: String): List<Element> {
        val nodes = getElementsByTagName(name)
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun Document.first(name: String): Element? =
        getElementsByTagName(name).let { if (it.length > 0) it.item(0) as? Element else null }

    private fun Element.attr(name: String): String =
        if (hasAttribute(name)) getAttribute(name) else ""

    private fun Element.intAttr(name: String, default: Int = 0): Int =
        attr(name).toIntOrNull() ?: default

    private fun Element.doubleAttr(name: String, default: Double = 0.0): Double =
        attr(name).toDoubleOrNull() ?: default

    private fun Element.optionalDoubleAttr(name: String): Double? =
        attr(name).takeIf { it.isNotBlank() }?.toDoubleOrNull()

    private fun Element.filterGroup(name: String): StoredFilterGroup {
        val parts = attr(name).split('|', limit = 2)
        return if (parts.size == 2) StoredFilterGroup(parts[0].toIntOrNull() ?: 0, parts[1])
        else StoredFilterGroup()
    }

    private fun Element.setInt(name: String, value: Int) {
        if (value != 0) setAttribute(name, value.toString())
    }

    private fun Element.setAmount(name: String, value: Double?, omitNull: Boolean = false) {
        if (value == null && omitNull) return
        setAttribute(name, formatAmount(value ?: 0.0))
    }

    private fun Element.setText(name: String, value: String) {
        if (value.isNotEmpty()) setAttribute(name, value)
    }

    private fun formatAmount(value: Double): String =
        String.format(Locale.US, "%.12f", value)
            .trimEnd('0')
            .trimEnd('.')
            .ifEmpty { "0" }

    private val TEXT_ATTRIBUTES = setOf(
        "bankname", "info", "iso", "name", "smem", "symb", "tags", "title", "wording",
    )
}
