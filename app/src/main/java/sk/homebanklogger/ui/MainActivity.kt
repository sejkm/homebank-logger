package sk.homebanklogger.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Filter
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.TextViewCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.zxing.integration.android.IntentIntegrator
import sk.homebanklogger.R
import sk.homebanklogger.core.Account
import sk.homebanklogger.core.Category
import sk.homebanklogger.core.ConflictJournal
import sk.homebanklogger.core.FileSnapshot
import sk.homebanklogger.core.HomeBankDate
import sk.homebanklogger.core.HomeBankFlags
import sk.homebanklogger.core.HomeBankWallet
import sk.homebanklogger.core.HomeBankXml
import sk.homebanklogger.core.PendingChange
import sk.homebanklogger.core.SplitGrouping
import sk.homebanklogger.core.SplitLine
import sk.homebanklogger.core.StoredFilter
import sk.homebanklogger.core.StoredFilterMatcher
import sk.homebanklogger.core.Transaction
import sk.homebanklogger.core.WalletPreviewCache
import sk.homebanklogger.receipt.EkasaClient
import sk.homebanklogger.receipt.ReceiptSplitMode
import java.io.File
import java.io.FileOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var prefs: SharedPreferences

    private var wallet: HomeBankWallet? = null
    private var fileUri: Uri? = null
    private var openedSnapshot: FileSnapshot? = null
    private var lastSavedAtMillis: Long? = null
    private var canCheckCurrentFileConflicts = true
    private val pendingAdditions = mutableListOf<PendingChange>()
    private val addedOrdinals = mutableSetOf<Int>()
    private val dirtyOrdinals = mutableSetOf<Int>()
    private var pendingQifText: String? = null
    private var pendingWriteAccessWallet: HomeBankWallet? = null
    private var pendingAfterSaveAction: (() -> Unit)? = null
    private var openFileAfterFolderGrant = false
    private var hasUnsavedChanges = false
    private var savedWalletState: String? = null
    private data class PreparedRecovery(
        val wallet: HomeBankWallet,
        val generation: Long,
        val fingerprint: String,
        val bytes: ByteArray,
    )
    @Volatile private var preparedRecovery: PreparedRecovery? = null
    private var saveToolbarButton: ImageButton? = null
    private var headerSubtitleView: TextView? = null
    private var savingWallet = false
    private var saveDotVisible = true
    private val saveBlinkHandler = Handler(Looper.getMainLooper())
    private val saveBlink = object : Runnable {
        override fun run() {
            if (!savingWallet || isDestroyed) return
            saveDotVisible = !saveDotVisible
            updateSaveIcon()
            saveBlinkHandler.postDelayed(this, 350)
        }
    }

    private fun walletWriteBlocked(): Boolean {
        if (wallet?.hasDocument == false) {
            toast("Preparing file for editing. Please wait.")
            return true
        }
        if (!savingWallet) return false
        toast("Saving file. Please wait.")
        return true
    }
    private var currentAccountFilter: Int? = null
    private var screen = Screen.OPEN
    private var showInactiveAccounts = false
    private var showAccountDetails = false
    private var accountGroupBy = GroupBy.GROUP
    private var accountScrollY = 0
    private var nightMode = false
    private var followSystemTheme = false
    private var reportReturnScreen = Screen.ACCOUNTS
    private var reportReturnAccount: Int? = null
    private val collapsedReportCategories = mutableSetOf<Int>()
    private var selectedReportCategoryKey: Int? = null
    private val expandedReportTransactions = mutableSetOf<Int>()
    private var reportScrollY = 0
    private var reportDividerRatio = 0.5f
    private var reportSortColumn = ReportSort.TOTAL
    private var reportSortAscending = false
    private var reportDetailSortColumn = ReportDetailSort.DATE
    private var reportDetailSortAscending = false
    private var txnSortColumn = TxnSort.DATE
    private var txnSortAscending = false
    private var txnFilterText = ""
    private var txnFilterFrom = ""
    private var txnFilterTo = ""
    private val selectedTxnOrdinals = mutableSetOf<Int>()
    private var transactionRecycler: RecyclerView? = null
    private var transactionScrollAccountKey: Int? = null
    private var transactionScrollPosition = RecyclerView.NO_POSITION
    private var transactionScrollOffset = 0
    private var refreshVisibleTransactionList: (() -> Unit)? = null
    private val collapsedGroups = mutableSetOf<String>()
    private var pendingQrResult: ((String) -> Unit)? = null
    private var appUnlocked = false
    private var backgroundedAtElapsed = 0L
    private var authInProgress = false
    private var pendingUnlockAction: (() -> Unit)? = null
    private var animateLastSavedOnNextRender = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingTransactionFilterRefresh: Runnable? = null
    private val temporaryColumnWidths = mutableMapOf<String, Int>()
    private val resizableColumnViews = mutableMapOf<String, MutableList<View>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("homebank_logger_settings", MODE_PRIVATE)
        followSystemTheme = prefs.getBoolean(PREF_FOLLOW_SYSTEM_THEME, false)
        nightMode = if (followSystemTheme) deviceNightMode() else prefs.getBoolean(PREF_NIGHT_MODE, false)
        reportSortColumn = runCatching {
            ReportSort.valueOf(prefs.getString(PREF_REPORT_SORT, ReportSort.TOTAL.name).orEmpty())
        }.getOrDefault(ReportSort.TOTAL)
        reportSortAscending = prefs.getBoolean(PREF_REPORT_SORT_ASCENDING, false)
        reportDetailSortColumn = runCatching {
            ReportDetailSort.valueOf(prefs.getString(PREF_REPORT_DETAIL_SORT, ReportDetailSort.DATE.name).orEmpty())
        }.getOrDefault(ReportDetailSort.DATE)
        reportDetailSortAscending = prefs.getBoolean(PREF_REPORT_DETAIL_SORT_ASCENDING, false)
        applySystemColors()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_PAGE)
        }
        setContentView(root)
        applyEdgeToEdgeInsets()
        if (prefAppLock()) {
            renderLockScreen()
            authenticateApp {
                if (!tryLoadLastWallet()) renderOpenScreen()
            }
        } else {
            appUnlocked = true
            if (!tryLoadLastWallet()) renderOpenScreen()
        }
    }

    override fun onResume() {
        super.onResume()
        if (followSystemTheme && nightMode != deviceNightMode()) {
            nightMode = deviceNightMode()
            applySystemColors()
            when (screen) {
                Screen.ACCOUNTS -> renderAccounts()
                Screen.TRANSACTIONS -> renderTransactions(currentAccountFilter)
                Screen.REPORT -> renderStatistics()
                Screen.OPEN -> if (wallet == null) renderOpenScreen() else renderAccounts()
            }
        }
        if (prefAppLock() && appUnlocked && authenticationExpired()) {
            appUnlocked = false
            renderLockScreen()
            authenticateApp {
                if (wallet != null) renderAccounts() else if (!tryLoadLastWallet()) renderOpenScreen()
            }
        } else if (appUnlocked) {
            backgroundedAtElapsed = 0L
        }
    }

    override fun onStop() {
        if (appUnlocked && !isChangingConfigurations) {
            backgroundedAtElapsed = SystemClock.elapsedRealtime()
        }
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            Screen.TRANSACTIONS -> {
                if (selectedTxnOrdinals.isNotEmpty()) {
                    selectedTxnOrdinals.clear()
                    refreshVisibleTransactionList?.invoke() ?: renderTransactions(currentAccountFilter)
                } else {
                    renderAccounts()
                }
            }
            Screen.ACCOUNTS -> {
                if (savingWallet && walletWriteBlocked()) return
                if (hasUnsavedChanges) showUnsavedExitDialog() else moveTaskToBack(true)
            }
            Screen.REPORT -> closeReportDetailOrReturn()
            Screen.OPEN -> super.onBackPressed()
        }
    }

    private fun showUnsavedExitDialog() {
        showUnsavedChangesDialog(
            title = "Save changes before leaving?",
            saveAction = { saveWallet { moveTaskToBack(true) } },
            discardAction = { discardUnsavedChanges { moveTaskToBack(true) } },
        )
    }

    private fun showUnsavedChangesDialog(
        title: String,
        saveAction: () -> Unit,
        discardAction: () -> Unit,
    ) {
        dialogBuilder()
            .setTitle(title)
            .setMessage("There are changes that have not been saved to the HomeBank file.")
            .setPositiveButton("Save") { _, _ -> saveAction() }
            .setNeutralButton("Discard") { _, _ -> discardAction() }
            .setNegativeButton("Stay", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (scan != null) {
            val qrResult = pendingQrResult
            pendingQrResult = null
            if (scan.contents.isNullOrBlank()) {
                toast("No QR code read")
            } else {
                qrResult?.invoke(scan.contents)
            }
            return
        }

        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_APP_AUTH) {
            authInProgress = false
            if (resultCode == RESULT_OK) {
                completeAppUnlock()
            } else {
                appUnlocked = false
                renderLockScreen()
                toast("Authentication is required")
            }
            return
        }
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_SYNC_FOLDER) openFileAfterFolderGrant = false
            if (requestCode == REQ_WRITE_ACCESS_XHB) {
                pendingWriteAccessWallet = null
            }
            if (requestCode == REQ_WRITE_ACCESS_XHB || requestCode == REQ_SAVE_AS_XHB || requestCode == REQ_EXPORT_QIF) {
                pendingAfterSaveAction = null
            }
            return
        }
        when (requestCode) {
            REQ_SYNC_FOLDER -> data?.data?.let { uri ->
                runCatching {
                    val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    require(flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) {
                        "The folder must allow reading and writing"
                    }
                    contentResolver.takePersistableUriPermission(uri, flags)
                    prefs.edit().putString(PREF_SYNC_FOLDER, uri.toString()).apply()
                    // Bind only a file actually contained in the granted folder.
                    fileUri?.let { bindFileToSyncFolder(it) }
                    if (openFileAfterFolderGrant) {
                        openFileAfterFolderGrant = false
                        openFile()
                    } else toast("Sync folder access granted")
                }.onFailure { toast(it.message ?: "Cannot access folder") }
            }
            REQ_OPEN_XHB -> data?.data?.let { uri ->
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                loadWallet(uri)
            }
            REQ_EXPORT_QIF -> data?.data?.let { uri ->
                val text = pendingQifText ?: return
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                pendingQifText = null
                pendingAfterSaveAction = null
                toast("QIF exported")
            }
            REQ_SAVE_AS_XHB -> data?.data?.let { uri ->
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                wallet?.let { currentWallet ->
                    writeWallet(uri, currentWallet, canReadBackForConflictCheck = false) {
                        toast(it.message ?: "Save as failed")
                    }
                }
            }
            REQ_WRITE_ACCESS_XHB -> data?.data?.let { uri ->
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                val currentWallet = pendingWriteAccessWallet ?: wallet ?: return
                pendingWriteAccessWallet = null
                writeWallet(uri, currentWallet) { showWriteAccessDialog(currentWallet) }
            }
        }
    }

    private fun renderOpenScreen() {
        screen = Screen.OPEN
        root.removeAllViews()
        addHeader("Homebank Logger", "Open a HomeBank .xhb file")
        root.addView(primaryButton("Open .xhb file") { openFile() }, matchWrap())
        root.addView(primaryButton("Sync folder access") { requestSyncFolderAccess() }, matchWrap())
    }

    private fun renderLockScreen() {
        screen = Screen.OPEN
        root.removeAllViews()
        addHeader("Homebank Logger", "Locked")
        root.addView(iconTextButton(R.drawable.ic_unlock_homebank, "Unlock") {
            authenticateApp {
                if (wallet != null) renderAccounts() else if (!tryLoadLastWallet()) renderOpenScreen()
            }
        }, matchWrap())
    }

    private fun renderAccounts() {
        val wallet = wallet ?: return renderOpenScreen()
        cancelPendingTransactionFilterRefresh()
        if (screen == Screen.TRANSACTIONS) clearTransactionFilters()
        if (screen != Screen.ACCOUNTS) resetResizableColumns("accounts:")
        clearResizableColumnViews("accounts:")
        screen = Screen.ACCOUNTS
        currentAccountFilter = null
        selectedTxnOrdinals.clear()
        wallet.withRecomputedBalances()
        root.removeAllViews()
        addHeader(wallet.title.ifBlank { "HomeBank file" }, openedFileLabel())
        addIconToolbar(
            ToolAction(R.drawable.ic_file_open_homebank, "Open") { openFileWithUnsavedCheck() },
            ToolAction(saveIcon(), "Save") { saveWallet() },
            ToolAction(R.drawable.ic_hb_ope_show, "All transactions") { renderTransactions(null) },
            ToolAction(R.drawable.ic_hb_ope_add, "Add") { showTransactionEditor(null, null) },
            ToolAction(R.drawable.ic_camera_homebank, "Scan receipt") { scanReceipt(null) },
            ToolAction(R.drawable.ic_statistics_homebank, "Statistics") { showStatistics(Screen.ACCOUNTS, null) },
            ToolAction(themeToggleIcon(), themeToggleLabel()) { toggleNightMode() },
            ToolAction(R.drawable.ic_settings_homebank, "Settings") { showSettingsDialog() },
            ToolAction(R.drawable.ic_expand_all_homebank, "Expand all") {
                collapsedGroups.clear()
                renderAccounts()
            },
            ToolAction(R.drawable.ic_collapse_all_homebank, "Collapse all") {
                collapsedGroups.clear()
                collapsedGroups.addAll(groupedAccounts(wallet, visibleSummaryAccounts(wallet)).map { it.title })
                renderAccounts()
            },
        )

        val table = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(12))
        }
        table.addView(accountHeaderRow())

        val accounts = visibleSummaryAccounts(wallet)
        groupedAccounts(wallet, accounts).forEach { group ->
            table.addView(groupHeader(group.title, group.accounts))
            if (!collapsedGroups.contains(group.title)) {
                group.accounts.forEach { account ->
                    table.addView(accountRow(wallet, account))
                }
            }
            table.addView(accountTotalRow(wallet, group.title, group.accounts))
        }
        table.addView(accountGrandTotalRow(wallet, accounts))

        val scroll = ScrollView(this)
        if (showAccountDetails) {
            val hScroll = HorizontalScrollView(this)
            hScroll.addView(table)
            scroll.addView(hScroll)
        } else {
            scroll.addView(table, ViewGroup.LayoutParams(-1, -2))
        }
        val swipeRefresh = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(COLOR_INCOME)
            setProgressBackgroundColorSchemeColor(COLOR_SURFACE)
            setOnRefreshListener {
                if (hasUnsavedChanges) {
                    isRefreshing = false
                    toast("Save or discard changes before reloading")
                } else {
                    reloadCurrentWallet { isRefreshing = false }
                }
            }
            addView(scroll, ViewGroup.LayoutParams(-1, -1))
        }
        root.addView(swipeRefresh, LinearLayout.LayoutParams(-1, 0, 1f))
        scroll.post { scroll.scrollTo(0, accountScrollY) }
    }

    private fun renderTransactions(accountKey: Int?) {
        val wallet = wallet ?: return
        val continuingSameList = screen == Screen.TRANSACTIONS && currentAccountFilter == accountKey
        if (continuingSameList) {
            captureTransactionScrollPosition()
        } else {
            transactionScrollPosition = RecyclerView.NO_POSITION
            transactionScrollOffset = 0
        }
        transactionScrollAccountKey = accountKey
        cancelPendingTransactionFilterRefresh()
        if (screen != Screen.TRANSACTIONS || currentAccountFilter != accountKey) resetResizableColumns("txn:")
        screen = Screen.TRANSACTIONS
        currentAccountFilter = accountKey
        root.removeAllViews()
        val accountName = accountKey?.let { wallet.account(it)?.name } ?: "All transactions"
        addHeader(accountName, "")
        addIconToolbar(
            ToolAction(R.drawable.ic_back_curved_homebank, "Back") { renderAccounts() },
            ToolAction(saveIcon(), "Save") { saveWallet() },
            ToolAction(R.drawable.ic_hb_ope_add, "Add") { showTransactionEditor(null, accountKey) },
            ToolAction(R.drawable.ic_camera_homebank, "Scan receipt") { scanReceipt(accountKey) },
            ToolAction(R.drawable.ic_statistics_homebank, "Statistics") { showStatistics(Screen.TRANSACTIONS, accountKey) },
            ToolAction(themeToggleIcon(), themeToggleLabel()) { toggleNightMode() },
            ToolAction(R.drawable.ic_settings_homebank, "Settings") { showSettingsDialog() },
        )

        val search = input("Search payee, category, memo, number", txnFilterText)
        val from = input("From yyyy-mm-dd", txnFilterFrom)
        val to = input("To yyyy-mm-dd", txnFilterTo)
        enableFilterClearButton(search)
        enableFilterClearButton(from)
        enableFilterClearButton(to)
        val statistics = TextView(this).apply {
            textSize = 12f
            setTextColor(COLOR_TEXT)
            setSingleLine(true)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this,
                9,
                12,
                1,
                TypedValue.COMPLEX_UNIT_SP,
            )
        }
        var lookups = TransactionLookups.from(wallet)
        val columns = visibleTransactionColumns(accountKey != null)
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            itemAnimator = null
            setHasFixedSize(false)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        transactionRecycler = recycler
        var filteredTransactions = emptyList<Transaction>()
        var runningBalances = emptyMap<Int, Double>()

        lateinit var adapter: RecyclerView.Adapter<TransactionViewHolder>
        adapter = object : RecyclerView.Adapter<TransactionViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TransactionViewHolder =
                TransactionViewHolder(LinearLayout(parent.context))

            override fun getItemCount(): Int = filteredTransactions.size

            override fun onBindViewHolder(holder: TransactionViewHolder, position: Int) {
                val txn = filteredTransactions[position]
                bindTransactionRow(
                    row = holder.row,
                    wallet = wallet,
                    lookups = lookups,
                    txn = txn,
                    showBalance = accountKey != null,
                    balance = runningBalances[txn.ordinal],
                    columns = columns,
                    selected = txn.ordinal in selectedTxnOrdinals,
                    onSelectionChanged = {
                        if (!selectedTxnOrdinals.add(txn.ordinal)) selectedTxnOrdinals.remove(txn.ordinal)
                        statistics.text = transactionStatistics(wallet, lookups, filteredTransactions, accountKey)
                        holder.bindingAdapterPosition
                            .takeIf { it != RecyclerView.NO_POSITION }
                            ?.let { notifyItemChanged(it) }
                    },
                )
            }
        }
        recycler.adapter = adapter

        fun refresh(scrollToTop: Boolean = true, rebuildLookups: Boolean = false) {
            if (rebuildLookups) lookups = TransactionLookups.from(wallet)
            clearResizableColumnViews("txn:")
            header.removeAllViews()
            header.addView(transactionHeaderRow(columns) { column ->
                if (txnSortColumn == column) {
                    txnSortAscending = !txnSortAscending
                } else {
                    txnSortColumn = column
                    txnSortAscending = column != TxnSort.DATE
                }
                refresh()
            })
            val needsBalances = accountKey != null &&
                (TxnColumn.BALANCE in columns || txnSortColumn == TxnSort.BALANCE)
            runningBalances = if (needsBalances) runningBalances(wallet, accountKey) else emptyMap()
            val needle = search.text.toString().trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            val fromJulian = parseFilterDate(from.text.toString())
            val toJulian = parseFilterDate(to.text.toString())
            filteredTransactions = wallet.transactions
                .asSequence()
                .filter { accountKey == null || it.accountKey == accountKey }
                .filter { matchesText(it, needle, lookups) }
                .filter { matchesDate(it, fromJulian, toJulian) }
                .sortedWith(transactionComparator(lookups, runningBalances))
                .toList()
            statistics.text = transactionStatistics(wallet, lookups, filteredTransactions, accountKey)
            adapter.notifyDataSetChanged()
            if (scrollToTop && filteredTransactions.isNotEmpty()) recycler.scrollToPosition(0)
        }

        fun updateStoredFilters() {
            txnFilterText = search.text.toString()
            txnFilterFrom = from.text.toString()
            txnFilterTo = to.text.toString()
        }

        val fullTextWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateStoredFilters()
                cancelPendingTransactionFilterRefresh()
                pendingTransactionFilterRefresh = Runnable {
                    pendingTransactionFilterRefresh = null
                    if (screen == Screen.TRANSACTIONS && currentAccountFilter == accountKey) refresh()
                }.also { mainHandler.postDelayed(it, TRANSACTION_FILTER_DELAY_MS) }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        }
        val dateWatcher = simpleWatcher {
            updateStoredFilters()
            cancelPendingTransactionFilterRefresh()
            refresh()
        }
        search.addTextChangedListener(fullTextWatcher)
        from.addTextChangedListener(dateWatcher)
        to.addTextChangedListener(dateWatcher)

        root.addView(search, matchWrap())
        root.addView(horizontalWeighted(dateFilterBox(from), dateFilterBox(to)), matchWrap())
        root.addView(statistics, matchWrap())

        val hScroll = HorizontalScrollView(this).apply { isFillViewport = true }
        val table = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(-2, -2))
            addView(recycler, LinearLayout.LayoutParams(-2, 0, 1f))
        }
        hScroll.addView(table, ViewGroup.LayoutParams(-2, -1))
        root.addView(hScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val restorePosition = transactionScrollPosition.takeIf {
            continuingSameList && transactionScrollAccountKey == accountKey && it != RecyclerView.NO_POSITION
        }
        refresh(scrollToTop = restorePosition == null)
        refreshVisibleTransactionList = { refresh(scrollToTop = false, rebuildLookups = true) }
        if (restorePosition != null) {
            recycler.post {
                val itemCount = recycler.adapter?.itemCount ?: 0
                if (itemCount > 0) {
                    (recycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(
                        restorePosition.coerceAtMost(itemCount - 1),
                        transactionScrollOffset,
                    )
                }
            }
        }
    }

    private fun captureTransactionScrollPosition() {
        val recycler = transactionRecycler ?: return
        val layoutManager = recycler.layoutManager as? LinearLayoutManager ?: return
        val position = layoutManager.findFirstVisibleItemPosition()
        if (position == RecyclerView.NO_POSITION) return
        transactionScrollPosition = position
        transactionScrollOffset = layoutManager.findViewByPosition(position)?.top ?: 0
    }

    private fun showStatistics(returnScreen: Screen, returnAccount: Int?) {
        reportReturnScreen = returnScreen
        reportReturnAccount = returnAccount
        reportScrollY = 0
        reportDividerRatio = 0.5f
        renderStatistics()
    }

    private fun returnFromStatistics() {
        if (reportReturnScreen == Screen.TRANSACTIONS) renderTransactions(reportReturnAccount) else renderAccounts()
    }

    private fun closeReportDetailOrReturn() {
        if (prefs.getBoolean(PREF_REPORT_DETAILS, false)) {
            reportScrollY = currentReportScrollY()
            selectedReportCategoryKey = null
            expandedReportTransactions.clear()
            prefs.edit().putBoolean(PREF_REPORT_DETAILS, false).apply()
            renderStatistics()
        } else {
            returnFromStatistics()
        }
    }

    private val reportExecutor = Executors.newSingleThreadExecutor()
    private var reportJob: Future<*>? = null
    private var reportGeneration = 0L
    private var reportDataRevision = 0L
    private var reportCacheWallet: HomeBankWallet? = null
    private val reportDataCache = android.util.LruCache<ReportQuery, ReportData>(8)

    override fun onDestroy() {
        saveBlinkHandler.removeCallbacks(saveBlink)
        reportJob?.cancel(true)
        reportExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun renderStatistics() {
        val wallet = wallet ?: return renderOpenScreen()
        if (screen != Screen.REPORT) resetResizableColumns("report:")
        screen = Screen.REPORT
        root.removeAllViews()
        addHeader("Statistics", "Categories in ${wallet.currency(wallet.baseCurrencyKey)?.iso.orEmpty()}")
        addStatisticsToolbar(
            wallet,
            ToolAction(R.drawable.ic_back_curved_homebank, "Back") { closeReportDetailOrReturn() },
            ToolAction(themeToggleIcon(), themeToggleLabel()) { toggleNightMode() },
            ToolAction(R.drawable.ic_expand_all_homebank, "Expand all") {
                collapsedReportCategories.clear()
                renderStatistics()
            },
            ToolAction(R.drawable.ic_collapse_all_homebank, "Collapse all") {
                collapsedReportCategories.clear()
                collapsedReportCategories += wallet.categories.filter { parent ->
                    wallet.categories.any { it.parentKey == parent.key }
                }.map { it.key }
                renderStatistics()
            },
        )

        val selectedFilterKey = prefs.getInt(PREF_REPORT_FILTER, 0)
        val selectedFilter = wallet.filters.firstOrNull { it.key == selectedFilterKey }

        val from = input("From yyyy-mm-dd", prefs.getString(PREF_REPORT_FROM, "").orEmpty())
        val to = input("To yyyy-mm-dd", prefs.getString(PREF_REPORT_TO, "").orEmpty())
        val includeTransfers = CheckBox(this).apply {
            text = "Include transfers"
            isChecked = prefs.getBoolean(PREF_REPORT_INCLUDE_TRANSFERS, false)
            isEnabled = selectedFilter == null
            alpha = if (isEnabled) 1f else 0.45f
            setTextColor(COLOR_TEXT)
            setPadding(dp(10), 0, dp(10), 0)
        }
        val showDetails = CheckBox(this).apply {
            text = "Detail"
            isChecked = prefs.getBoolean(PREF_REPORT_DETAILS, false)
            setTextColor(COLOR_TEXT)
            setPadding(dp(4), 0, dp(10), 0)
        }
        enableFilterClearButton(from)
        enableFilterClearButton(to)
        val table = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val detailTable = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun refreshReport() {
            reportJob?.cancel(true)
            val generation = ++reportGeneration
            val savedScrollY = if (table.childCount == 0) reportScrollY else currentReportScrollY()
            if (reportCacheWallet !== wallet) {
                reportDataCache.evictAll()
                reportCacheWallet = wallet
            }
            clearResizableColumnViews("report:")
            prefs.edit()
                .putString(PREF_REPORT_FROM, from.text.toString())
                .putString(PREF_REPORT_TO, to.text.toString())
                .apply()
            table.removeAllViews()
            detailTable.removeAllViews()
            table.addView(TextView(this).apply {
                text = "Počítam..."
                setTextColor(COLOR_TEXT)
                setPadding(dp(12), dp(16), dp(12), dp(16))
            })
            val query = ReportQuery(wallet, reportDataRevision, from.text.toString(), to.text.toString(),
                selectedFilter != null || includeTransfers.isChecked, selectedFilter)
            val detailsEnabled = showDetails.isChecked
            val selectedKey = selectedReportCategoryKey
            val collapsed = collapsedReportCategories.toSet()
            val summarySort = reportSortColumn
            val summaryAscending = reportSortAscending
            val detailSort = reportDetailSortColumn
            val detailAscending = reportDetailSortAscending
            reportJob = reportExecutor.submit {
                val result = runCatching {
                    val data = reportData(query)
                    val report = buildCategoryReport(wallet, data, collapsed, summarySort, summaryAscending)
                    val key = if (!detailsEnabled) null else {
                        selectedKey?.takeIf { key -> report.rows.any { it.key == key } }
                            ?: report.rows.firstOrNull()?.key
                    }
                    val details = if (key == null) emptyList() else
                        buildReportDetails(wallet, key, data, selectedFilter, detailSort, detailAscending)
                    Triple(report, key, details)
                }
                runOnUiThread {
                    if (isDestroyed || generation != reportGeneration || screen != Screen.REPORT || this.wallet !== wallet) return@runOnUiThread
                    result.onFailure { error ->
                        table.removeAllViews()
                        toast(error.message ?: "Cannot calculate statistics")
                    }.onSuccess { (report, key, details) ->
            table.removeAllViews()
            selectedReportCategoryKey = key
            table.addView(reportHeaderRow { sort ->
                if (reportSortColumn == sort) {
                    reportSortAscending = !reportSortAscending
                } else {
                    reportSortColumn = sort
                    reportSortAscending = sort == ReportSort.CATEGORY
                }
                prefs.edit()
                    .putString(PREF_REPORT_SORT, reportSortColumn.name)
                    .putBoolean(PREF_REPORT_SORT_ASCENDING, reportSortAscending)
                    .apply()
                refreshReport()
            })
            if (!showDetails.isChecked) {
                selectedReportCategoryKey = null
            } else if (selectedReportCategoryKey !in report.rows.map { it.key }) {
                selectedReportCategoryKey = report.rows.firstOrNull()?.key
            }
            report.rows.forEach { row ->
                table.addView(reportCategoryRow(wallet, row, showDetails.isChecked, {
                    if (!collapsedReportCategories.add(row.key)) collapsedReportCategories.remove(row.key)
                    refreshReport()
                }, {
                    selectedReportCategoryKey = row.key
                    expandedReportTransactions.clear()
                    refreshReport()
                }, {
                    reportScrollY = currentReportScrollY()
                    selectedReportCategoryKey = row.key
                    expandedReportTransactions.clear()
                    prefs.edit().putBoolean(PREF_REPORT_DETAILS, true).apply()
                    renderStatistics()
                }))
            }
            table.addView(reportTotalRow(wallet, report.total))
            table.post {
                if (generation == reportGeneration) (table.parent as? ScrollView)?.scrollTo(0, savedScrollY)
            }
            detailTable.removeAllViews()
            if (showDetails.isChecked) {
                val detailColumns = visibleReportDetailColumns()
                detailTable.addView(reportDetailHeaderRow(detailColumns) { sort ->
                    if (reportDetailSortColumn == sort) {
                        reportDetailSortAscending = !reportDetailSortAscending
                    } else {
                        reportDetailSortColumn = sort
                        reportDetailSortAscending = sort != ReportDetailSort.DATE && sort != ReportDetailSort.AMOUNT
                    }
                    prefs.edit()
                        .putString(PREF_REPORT_DETAIL_SORT, reportDetailSortColumn.name)
                        .putBoolean(PREF_REPORT_DETAIL_SORT_ASCENDING, reportDetailSortAscending)
                        .apply()
                    refreshReport()
                })
                val categoryKey = selectedReportCategoryKey
                if (categoryKey != null) {
                    val items = details.flatMap { detail ->
                        listOf(detail to null) + if (detail.transaction.ordinal in expandedReportTransactions)
                            detail.splits.map { detail to it } else emptyList()
                    }
                    val list = RecyclerView(this).apply {
                        layoutManager = LinearLayoutManager(this@MainActivity)
                        itemAnimator = null
                        adapter = object : RecyclerView.Adapter<TransactionViewHolder>() {
                            override fun getItemCount() = items.size
                            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                                TransactionViewHolder(LinearLayout(parent.context).apply {
                                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                                })
                            override fun onBindViewHolder(holder: TransactionViewHolder, position: Int) {
                                fun unregister(view: View) {
                                    resizableColumnViews.values.forEach { it.remove(view) }
                                    if (view is ViewGroup) for (index in 0 until view.childCount) unregister(view.getChildAt(index))
                                }
                                unregister(holder.row)
                                holder.row.removeAllViews()
                                val (detail, split) = items[position]
                                val row = if (split != null) reportDetailSplitRow(wallet, detail.transaction, split, detailColumns)
                                else reportDetailRow(wallet, detail, detailColumns, { ordinal ->
                                    if (!expandedReportTransactions.add(ordinal)) expandedReportTransactions.remove(ordinal)
                                    refreshReport()
                                }, {
                                    reportScrollY = currentReportScrollY()
                                    showTransactionEditor(detail.transaction, detail.transaction.accountKey)
                                })
                                holder.row.addView(row, LinearLayout.LayoutParams(-1, -2))
                            }
                        }
                    }
                    detailTable.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
                }
            }
                    }
                }
            }
        }

        val dateWatcher = simpleWatcher { refreshReport() }
        from.addTextChangedListener(dateWatcher)
        to.addTextChangedListener(dateWatcher)
        includeTransfers.setOnCheckedChangeListener { _, checked ->
            if (selectedFilter != null) return@setOnCheckedChangeListener
            prefs.edit().putBoolean(PREF_REPORT_INCLUDE_TRANSFERS, checked).apply()
            refreshReport()
        }
        showDetails.setOnCheckedChangeListener { _, checked ->
            reportScrollY = currentReportScrollY()
            prefs.edit().putBoolean(PREF_REPORT_DETAILS, checked).apply()
            expandedReportTransactions.clear()
            renderStatistics()
        }
        root.addView(horizontalWeighted(includeTransfers, showDetails), matchWrap())
        root.addView(horizontalWeighted(dateFilterBox(from), dateFilterBox(to)), matchWrap())
        val reportPane = scrollableReportTable(table, reportScrollY)
        if (showDetails.isChecked) {
            val detailPane = HorizontalScrollView(this).apply {
                addView(detailTable, ViewGroup.LayoutParams(-2, -1))
            }
            root.addView(reportSplitPane(reportPane, detailPane), LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            root.addView(reportPane, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        refreshReport()
    }

    private fun reportData(query: ReportQuery): ReportData {
        reportDataCache.get(query)?.let { return it }
        val wallet = query.wallet
        val storedFilter = query.filter
        val from = parseFilterDate(query.from)
        val to = parseFilterDate(query.to)
        val accounts = wallet.accounts.associateBy { it.key }
        val categoryKeys = wallet.categories.map { it.key }.toSet()
        val direct = mutableMapOf<Int, ReportAmounts>()
        val transactions = wallet.transactions
            .asSequence()
            .onEach { if (Thread.currentThread().isInterrupted) throw InterruptedException() }
            .filterNot { it.status == HomeBankFlags.TXN_STATUS_VOID }
            .filter { query.includeTransfers || !it.isTransfer }
            .filter { storedFilter == null || StoredFilterMatcher.matchesTransactionFields(wallet, storedFilter, it) }
            .filter { matchesDate(it, from, to) }
            .toList()
        transactions
            .forEach { txn ->
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val currencyKey = accounts[txn.accountKey]?.currencyKey ?: wallet.baseCurrencyKey
                if (txn.splits.isEmpty()) {
                    val categoryKey = txn.categoryKey.takeIf { it in categoryKeys } ?: 0
                    if (storedFilter != null && !StoredFilterMatcher.matchesCategory(storedFilter, categoryKey)) return@forEach
                    direct[categoryKey] = direct.getOrDefault(categoryKey, ReportAmounts.ZERO)
                        .plusAmount(wallet.amountInBase(txn.amount, currencyKey))
                } else {
                    txn.splits
                        .filter { storedFilter == null || StoredFilterMatcher.matchesCategory(storedFilter, it.categoryKey) }
                        .forEach { split ->
                        val categoryKey = split.categoryKey.takeIf { it in categoryKeys } ?: 0
                        direct[categoryKey] = direct.getOrDefault(categoryKey, ReportAmounts.ZERO)
                            .plusAmount(wallet.amountInBase(split.amount, currencyKey))
                        }
                }
            }
        return ReportData(transactions, direct).also { reportDataCache.put(query, it) }
    }

    private fun buildCategoryReport(
        wallet: HomeBankWallet,
        data: ReportData,
        collapsed: Set<Int>,
        sort: ReportSort,
        ascending: Boolean,
    ): CategoryReport {
        val direct = data.direct
        val children = wallet.categories.groupBy { it.parentKey }
        val totals = mutableMapOf<Int, ReportAmounts>()
        fun categoryTotal(key: Int, visiting: MutableSet<Int> = mutableSetOf()): ReportAmounts {
            totals[key]?.let { return it }
            if (!visiting.add(key)) return direct.getOrDefault(key, ReportAmounts.ZERO)
            val total = children[key].orEmpty().fold(direct.getOrDefault(key, ReportAmounts.ZERO)) { sum, child ->
                sum + categoryTotal(child.key, visiting)
            }
            visiting.remove(key)
            totals[key] = total
            return total
        }

        val rows = mutableListOf<CategoryReportRow>()
        fun sortedCategories(categories: List<Category>): List<Category> {
            val comparator = when (sort) {
                ReportSort.CATEGORY -> compareBy<Category> { it.name.lowercase(Locale.ROOT) }
                ReportSort.EXPENSE -> compareBy { categoryTotal(it.key).expense }
                ReportSort.INCOME -> compareBy { categoryTotal(it.key).income }
                ReportSort.TOTAL -> compareBy { categoryTotal(it.key).total }
            }
            return categories.sortedWith(if (ascending) comparator else comparator.reversed())
        }

        fun appendCategory(category: Category, depth: Int) {
            val childCategories = children[category.key].orEmpty()
            val amounts = categoryTotal(category.key)
            if (amounts.isZero && childCategories.none { !categoryTotal(it.key).isZero }) return
            rows += CategoryReportRow(category.key, category.name, depth, childCategories.isNotEmpty(), amounts)
            if (category.key !in collapsed) {
                sortedCategories(childCategories).forEach { appendCategory(it, depth + 1) }
            }
        }

        val categoryKeys = wallet.categories.map { it.key }.toSet()
        sortedCategories(wallet.categories.filter { it.parentKey == 0 || it.parentKey !in categoryKeys })
            .forEach { appendCategory(it, 0) }
        direct[0]?.takeUnless { it.isZero }?.let {
            rows.add(0, CategoryReportRow(0, "Uncategorized", 0, false, it))
        }
        return CategoryReport(rows, direct.values.fold(ReportAmounts.ZERO, ReportAmounts::plus))
    }

    private fun reportHeaderRow(onSort: (ReportSort) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(COLOR_HEADER)
        setPadding(dp(4), dp(6), dp(4), dp(6))
        fun label(text: String, sort: ReportSort): String =
            text + if (reportSortColumn == sort) if (reportSortAscending) " ^" else " v" else ""
        addView(tableHeaderButton(label("Category", ReportSort.CATEGORY), 180, resizeKey = "report:summary:CATEGORY") { onSort(ReportSort.CATEGORY) })
        addView(tableHeaderButton(label("Expense", ReportSort.EXPENSE), 100, Gravity.END, "report:summary:EXPENSE") { onSort(ReportSort.EXPENSE) })
        addView(tableHeaderButton(label("Income", ReportSort.INCOME), 100, Gravity.END, "report:summary:INCOME") { onSort(ReportSort.INCOME) })
        addView(tableHeaderButton(label("Total", ReportSort.TOTAL), 100, Gravity.END, "report:summary:TOTAL") { onSort(ReportSort.TOTAL) })
    }

    private fun reportCategoryRow(
        wallet: HomeBankWallet,
        row: CategoryReportRow,
        showSelection: Boolean,
        onToggle: () -> Unit,
        onSelect: () -> Unit,
        onOpenDetail: () -> Unit,
    ): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(if (showSelection && selectedReportCategoryKey == row.key) COLOR_SELECTED else COLOR_SURFACE)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = when {
                        !row.hasChildren -> ""
                        row.key in collapsedReportCategories -> ">"
                        else -> "v"
                    }
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(COLOR_TEXT)
                    if (row.hasChildren) setOnClickListener { onToggle() }
                    setOnLongClickListener {
                        onOpenDetail()
                        true
                    }
                }, LinearLayout.LayoutParams(dp(28 + row.depth * 14), -1))
                addView(TextView(context).apply {
                    text = row.name
                    textSize = 14f
                    setTextColor(COLOR_TEXT)
                    if (row.hasChildren) setTypeface(null, Typeface.BOLD)
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(2), 0, dp(4), 0)
                    setOnClickListener { onSelect() }
                    setOnLongClickListener {
                        onOpenDetail()
                        true
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { onSelect() }
                setOnLongClickListener {
                    onOpenDetail()
                    true
                }
            }.also { registerResizableColumn(it, "report:summary:CATEGORY", 180) })
            addView(registerResizableColumn(reportAmountCell(row.amounts.expense, wallet, COLOR_EXPENSE), "report:summary:EXPENSE", 100))
            addView(registerResizableColumn(reportAmountCell(row.amounts.income, wallet, COLOR_INCOME), "report:summary:INCOME", 100))
            addView(registerResizableColumn(reportAmountCell(row.amounts.total, wallet, amountColor(row.amounts.total), showZero = true), "report:summary:TOTAL", 100))
            setOnLongClickListener {
                onOpenDetail()
                true
            }
        }

    private fun scrollableReportTable(table: View, initialScrollY: Int): View {
        val horizontal = HorizontalScrollView(this)
        val vertical = ScrollView(this)
        vertical.addView(table)
        vertical.post { vertical.scrollTo(0, initialScrollY) }
        horizontal.addView(vertical)
        return horizontal
    }

    private fun currentReportScrollY(): Int {
        fun find(view: View): ScrollView? {
            if (view is ScrollView) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    find(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }
        return find(root)?.scrollY ?: reportScrollY
    }

    private fun reportSplitPane(top: View, bottom: View): View = LinearLayout(this).apply pane@ {
        orientation = LinearLayout.VERTICAL
        val ratio = reportDividerRatio.coerceIn(0.2f, 0.8f)
        addView(top, LinearLayout.LayoutParams(-1, 0, ratio))
        addView(View(context).apply {
            setBackgroundColor(COLOR_HEADER)
            contentDescription = "Drag to resize report details"
            var startRawY = 0f
            var startTopHeight = 0
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawY = event.rawY
                        startTopHeight = top.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val available = (this@pane.height - dp(10)).coerceAtLeast(1)
                        val newRatio = ((startTopHeight + event.rawY - startRawY) / available).coerceIn(0.2f, 0.8f)
                        reportDividerRatio = newRatio
                        (top.layoutParams as LinearLayout.LayoutParams).weight = newRatio
                        (bottom.layoutParams as LinearLayout.LayoutParams).weight = 1f - newRatio
                        top.requestLayout()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val available = (this@pane.height - dp(10)).coerceAtLeast(1)
                        reportDividerRatio = (top.height.toFloat() / available).coerceIn(0.2f, 0.8f)
                        true
                    }
                    else -> false
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(10)))
        addView(bottom, LinearLayout.LayoutParams(-1, 0, 1f - ratio))
    }

    private fun buildReportDetails(
        wallet: HomeBankWallet,
        selectedCategoryKey: Int,
        data: ReportData,
        storedFilter: StoredFilter?,
        sort: ReportDetailSort,
        ascending: Boolean,
    ): List<ReportDetail> {
        val children = wallet.categories.groupBy { it.parentKey }
        val visibleKeys = mutableSetOf(selectedCategoryKey)
        fun addChildren(key: Int) {
            children[key].orEmpty().forEach { child ->
                if (visibleKeys.add(child.key)) addChildren(child.key)
            }
        }
        addChildren(selectedCategoryKey)

        val details = data.transactions.asSequence()
            .onEach { if (Thread.currentThread().isInterrupted) throw InterruptedException() }
            .mapNotNull { txn ->
                if (txn.splits.isEmpty()) {
                    if (txn.categoryKey in visibleKeys &&
                        (storedFilter == null || StoredFilterMatcher.matchesCategory(storedFilter, txn.categoryKey))
                    ) ReportDetail(txn, emptyList(), txn.amount) else null
                } else {
                    val matching = txn.splits.filter { split ->
                        split.categoryKey in visibleKeys &&
                            (storedFilter == null || StoredFilterMatcher.matchesCategory(storedFilter, split.categoryKey))
                    }
                    matching.takeIf { it.isNotEmpty() }?.let { ReportDetail(txn, it, it.sumOf(SplitLine::amount)) }
                }
            }
            .toList()
        val comparator = when (sort) {
            ReportDetailSort.ACCOUNT -> compareBy<ReportDetail> {
                wallet.account(it.transaction.accountKey)?.name.orEmpty().lowercase(Locale.ROOT)
            }
            ReportDetailSort.DATE -> compareBy<ReportDetail> { it.transaction.dateJulian }
                .thenBy { it.transaction.ordinal }
            ReportDetailSort.PAYEE -> compareBy<ReportDetail> {
                wallet.payee(it.transaction.payeeKey)?.name.orEmpty().lowercase(Locale.ROOT)
            }
            ReportDetailSort.CATEGORY -> compareBy<ReportDetail> { reportDetailCategory(wallet, it).lowercase(Locale.ROOT) }
            ReportDetailSort.STATUS -> compareBy<ReportDetail> { it.transaction.status }
            ReportDetailSort.AMOUNT -> compareBy<ReportDetail> {
                val currencyKey = wallet.account(it.transaction.accountKey)?.currencyKey ?: wallet.baseCurrencyKey
                wallet.amountInBase(it.amount, currencyKey)
            }
            ReportDetailSort.TAGS -> compareBy<ReportDetail> { it.transaction.tags.lowercase(Locale.ROOT) }
            ReportDetailSort.MEMO -> compareBy<ReportDetail> { it.transaction.memo.lowercase(Locale.ROOT) }
        }
        return details.sortedWith(if (ascending) comparator else comparator.reversed())
    }

    private fun visibleReportDetailColumns(): List<ReportDetailColumn> {
        val saved = prefs.getStringSet(PREF_REPORT_DETAIL_COLUMNS, null)
        val selected = saved?.mapNotNull { runCatching { ReportDetailColumn.valueOf(it) }.getOrNull() }?.toMutableSet()
            ?: ReportDetailColumn.entries.toMutableSet()
        if (!prefs.getBoolean(PREF_REPORT_DETAIL_TAGS_MIGRATED, false)) {
            selected += ReportDetailColumn.TAGS
            prefs.edit()
                .putStringSet(PREF_REPORT_DETAIL_COLUMNS, selected.map { it.name }.toSet())
                .putBoolean(PREF_REPORT_DETAIL_TAGS_MIGRATED, true)
                .apply()
        }
        return ReportDetailColumn.entries.filter { it in selected }
    }

    private fun showReportDetailColumnsDialog() {
        val columns = ReportDetailColumn.entries
        val selected = visibleReportDetailColumns().map { it.name }.toMutableSet()
        val checked = columns.map { it.name in selected }.toBooleanArray()
        dialogBuilder()
            .setTitle("Detail columns")
            .setMultiChoiceItems(columns.map { it.label }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) selected += columns[which].name else selected -= columns[which].name
            }
            .setPositiveButton("Apply") { _, _ ->
                prefs.edit().putStringSet(PREF_REPORT_DETAIL_COLUMNS, selected).apply()
                renderStatistics()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun reportDetailHeaderRow(
        columns: List<ReportDetailColumn>,
        onSort: (ReportDetailSort) -> Unit,
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(COLOR_HEADER)
        setPadding(dp(4), dp(6), dp(4), dp(6))
        fun label(text: String, sort: ReportDetailSort): String =
            text + if (reportDetailSortColumn == sort) if (reportDetailSortAscending) " ^" else " v" else ""
        addView(tableIconHeader(R.drawable.ic_settings_homebank, "Detail columns") { showReportDetailColumnsDialog() })
        columns.forEach { column ->
            addView(tableHeaderButton(label(column.label, column.sort), column.width, column.gravity, "report:detail:${column.name}") { onSort(column.sort) })
        }
    }

    private fun reportDetailCategory(wallet: HomeBankWallet, detail: ReportDetail): String = when {
        detail.splits.size > 1 -> "- split -"
        detail.splits.size == 1 -> wallet.category(detail.splits.first().categoryKey)?.fullName.orEmpty()
        else -> wallet.category(detail.transaction.categoryKey)?.fullName.orEmpty()
    }

    private fun reportDetailRow(
        wallet: HomeBankWallet,
        detail: ReportDetail,
        columns: List<ReportDetailColumn>,
        onToggle: (Int) -> Unit,
        onEdit: () -> Unit,
    ): View =
        LinearLayout(this).apply {
            val txn = detail.transaction
            val expandable = detail.splits.size > 1
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_SURFACE)
            setPadding(dp(4), dp(5), dp(4), dp(5))
            val categoryText = when {
                expandable && txn.ordinal in expandedReportTransactions -> "v - split -"
                expandable -> "> - split -"
                detail.splits.size == 1 -> wallet.category(detail.splits.first().categoryKey)?.fullName.orEmpty()
                else -> wallet.category(txn.categoryKey)?.fullName.orEmpty()
            }
            val currencyKey = wallet.account(txn.accountKey)?.currencyKey ?: wallet.baseCurrencyKey
            addView(tableText("", 28, COLOR_MUTED))
            columns.forEach { column ->
                when (column) {
                    ReportDetailColumn.ACCOUNT -> addView(tableText(wallet.account(txn.accountKey)?.name.orEmpty(), column.width, COLOR_TEXT))
                    ReportDetailColumn.DATE -> addView(tableText(txn.localDate.toString(), column.width, COLOR_TEXT))
                    ReportDetailColumn.PAYEE -> addView(tableText(wallet.payee(txn.payeeKey)?.name.orEmpty(), column.width, COLOR_TEXT))
                    ReportDetailColumn.CATEGORY -> addView((tableText(categoryText, column.width, COLOR_MUTED) as TextView).apply {
                        if (expandable) setOnClickListener { onToggle(txn.ordinal) }
                    })
                    ReportDetailColumn.STATUS -> addView(statusIconCell(txn, column.width))
                    ReportDetailColumn.AMOUNT -> addView(TextView(context).apply {
                        text = formatMoney(detail.amount, wallet, currencyKey)
                        textSize = 13f
                        gravity = Gravity.END
                        setTextColor(amountColor(detail.amount))
                        setPadding(dp(4), 0, dp(4), 0)
                    }, LinearLayout.LayoutParams(dp(column.width), -2))
                    ReportDetailColumn.TAGS -> addView(tableText(txn.tags, column.width, COLOR_MUTED))
                    ReportDetailColumn.MEMO -> addView(tableText(txn.memo, column.width, COLOR_MUTED))
                }
                registerResizableColumn(getChildAt(childCount - 1), "report:detail:${column.name}", column.width)
            }
            setOnClickListener { onEdit() }
        }

    private fun reportDetailSplitRow(
        wallet: HomeBankWallet,
        txn: Transaction,
        split: SplitLine,
        columns: List<ReportDetailColumn>,
    ): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_SURFACE)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(tableText("", 28, COLOR_MUTED))
            val currencyKey = wallet.account(txn.accountKey)?.currencyKey ?: wallet.baseCurrencyKey
            columns.forEach { column ->
                when (column) {
                    ReportDetailColumn.CATEGORY -> addView(tableText("  ${wallet.category(split.categoryKey)?.fullName.orEmpty()}", column.width, COLOR_MUTED))
                    ReportDetailColumn.AMOUNT -> addView(TextView(context).apply {
                        text = formatMoney(split.amount, wallet, currencyKey)
                        textSize = 13f
                        gravity = Gravity.END
                        setTextColor(amountColor(split.amount))
                        setPadding(dp(4), 0, dp(4), 0)
                    }, LinearLayout.LayoutParams(dp(column.width), -2))
                    ReportDetailColumn.TAGS -> addView(tableText(txn.tags, column.width, COLOR_MUTED))
                    ReportDetailColumn.MEMO -> addView(tableText(split.memo, column.width, COLOR_MUTED))
                    else -> addView(tableText("", column.width, COLOR_MUTED))
                }
                registerResizableColumn(getChildAt(childCount - 1), "report:detail:${column.name}", column.width)
            }
        }

    private fun reportTotalRow(wallet: HomeBankWallet, amounts: ReportAmounts): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(COLOR_GRAND_TOTAL)
            setPadding(dp(4), dp(8), dp(4), dp(8))
            addView(registerResizableColumn((tableText("Total", 180, COLOR_TEXT) as TextView).apply { setTypeface(null, Typeface.BOLD) }, "report:summary:CATEGORY", 180))
            addView(registerResizableColumn(reportAmountCell(amounts.expense, wallet, COLOR_EXPENSE, bold = true, showZero = true), "report:summary:EXPENSE", 100))
            addView(registerResizableColumn(reportAmountCell(amounts.income, wallet, COLOR_INCOME, bold = true, showZero = true), "report:summary:INCOME", 100))
            addView(registerResizableColumn(reportAmountCell(amounts.total, wallet, amountColor(amounts.total), bold = true, showZero = true), "report:summary:TOTAL", 100))
        }

    private fun reportAmountCell(
        value: Double,
        wallet: HomeBankWallet,
        color: Int,
        bold: Boolean = false,
        showZero: Boolean = false,
    ): View = TextView(this).apply {
        text = if (showZero || abs(value) >= 0.00001) formatMoney(value, wallet, wallet.baseCurrencyKey) else ""
        textSize = 13f
        gravity = Gravity.END
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(dp(2), 0, dp(10), 0)
        layoutParams = LinearLayout.LayoutParams(dp(100), -2)
    }

    private fun clearTransactionFilters() {
        txnFilterText = ""
        txnFilterFrom = ""
        txnFilterTo = ""
    }

    private fun cancelPendingTransactionFilterRefresh() {
        pendingTransactionFilterRefresh?.let { mainHandler.removeCallbacks(it) }
        pendingTransactionFilterRefresh = null
    }

    private fun enableFilterClearButton(edit: EditText) {
        fun updateIcon() {
            val clearIcon = if (edit.text.isNullOrEmpty()) {
                null
            } else {
                getDrawable(R.drawable.ic_clear_filter_homebank)?.mutate()?.apply {
                    setBounds(0, 0, dp(18), dp(18))
                }
            }
            edit.setCompoundDrawablesRelative(null, null, clearIcon, null)
        }

        edit.compoundDrawablePadding = dp(6)
        edit.addTextChangedListener(simpleWatcher { updateIcon() })
        edit.setOnTouchListener { _, event ->
            val clearIcon = edit.compoundDrawablesRelative[2]
            val clearStart = edit.width - edit.paddingEnd - (clearIcon?.bounds?.width() ?: 0)
            if (clearIcon != null && event.action == MotionEvent.ACTION_UP && event.x >= clearStart) {
                edit.setText("")
                true
            } else {
                false
            }
        }
        updateIcon()
    }

    private fun showTransactionEditor(
        existing: Transaction?,
        accountHint: Int?,
        receiptCode: String? = null,
        inherit: Boolean = false,
    ) {
        val wallet = wallet ?: return
        val returnScreen = screen
        fun returnFromEditor() {
            when (returnScreen) {
                Screen.TRANSACTIONS -> refreshVisibleTransactionList?.invoke() ?: renderTransactions(accountHint)
                Screen.REPORT -> renderStatistics()
                else -> renderAccounts()
            }
        }
        val editingExisting = if (inherit) null else existing
        val template = existing
        val splits = if (inherit && template?.isTransfer == true) mutableListOf() else template?.splits?.toMutableList() ?: mutableListOf()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }

        val typePicker = TypePicker(when {
            template?.isTransfer == true -> TxnType.TRANSFER
            template?.isIncome == true -> TxnType.INCOME
            else -> TxnType.EXPENSE
        })
        val date = input("Date yyyy-mm-dd", formatDate(if (inherit) LocalDate.now() else template?.localDate ?: LocalDate.now()))
        val amount = input("Amount", template?.amount?.let { "%.2f".format(Locale.US, abs(it)) } ?: "")
        val selectedAccount = template?.accountKey ?: accountHint ?: wallet.accounts.firstOrNull { !it.isClosed }?.key ?: wallet.accounts.firstOrNull()?.key ?: 0
        val accountInput = accountInput(wallet, selectedAccount)
        val destinationInput = accountInput(wallet, template?.destinationAccountKey ?: 0)
        val transferShownFromTarget = template?.isTransfer == true && template.amount > 0.0
        val templatePayMode = template?.let { transaction ->
            if (transaction.isTransfer && transaction.payMode == HomeBankFlags.PAYMODE_NONE && transaction.transferKey != 0) {
                wallet.transactions.firstOrNull {
                    it.ordinal != transaction.ordinal &&
                        it.transferKey == transaction.transferKey &&
                        it.payMode != HomeBankFlags.PAYMODE_NONE
                }?.payMode ?: transaction.payMode
            } else {
                transaction.payMode
            }
        } ?: HomeBankFlags.PAYMODE_NONE
        val payModeSpinner = keySpinnerWithIcons(paymentOptions(templatePayMode), templatePayMode) { paymentIcon(it) }
        val number = input("Number", template?.number.orEmpty())
        val payee = autoInput("Payee", wallet.payee(template?.payeeKey ?: 0)?.name.orEmpty(), wallet.payees.map { it.name })
        val category = autoInput("Category", wallet.category(template?.categoryKey ?: 0)?.fullName.orEmpty(), wallet.offeredCategories().map { it.fullName })
        val statusPicker = StatusPicker(
            if (inherit) HomeBankFlags.TXN_STATUS_NONE else template?.status ?: HomeBankFlags.TXN_STATUS_NONE,
            !inherit && template?.flags?.let { it and HomeBankFlags.OF_REMIND != 0 } == true,
        )
        val memo = autoInput("Memo", template?.memo.orEmpty(), memoSuggestions(wallet), showSuggestionsWhenEmpty = false)
        val tags = autoInput("Tags", template?.tags.orEmpty(), tagSuggestions(wallet))
        var lastUncategorizedWarningFingerprint: String? = null
        fun splitFingerprint(lines: List<SplitLine>): String =
            lines.joinToString("|") { "${it.categoryKey}:${it.amount}:${it.memo}:${it.tag}" }
        fun shouldWarnAboutUncategorized(lines: List<SplitLine>): Boolean {
            if (lines.none { it.categoryKey == 0 }) return false
            val fingerprint = splitFingerprint(lines)
            if (fingerprint == lastUncategorizedWarningFingerprint) return false
            lastUncategorizedWarningFingerprint = fingerprint
            return true
        }
        var categoryBeforeSplit = category.text.toString()
        val splitSummary = TextView(this).apply {
            textSize = 13f
            setTextColor(COLOR_MUTED)
            setPadding(0, dp(6), 0, dp(6))
        }
        lateinit var openSplitEditor: () -> Unit

        fun signedAmount(): Double {
            val raw = parseAmountInputOrNull(amount.text.toString()) ?: 0.0
            return when (typePicker.selectedType) {
                TxnType.INCOME -> abs(raw)
                TxnType.EXPENSE -> -abs(raw)
                TxnType.TRANSFER -> -abs(raw)
            }
        }

        fun updateSplitSummary() {
            val total = splits.sumOf { it.amount }
            val remainder = signedAmount() - total
            if (splits.isNotEmpty()) {
                amount.clearFocus()
                amount.isFocusable = false
                amount.isFocusableInTouchMode = false
                amount.isCursorVisible = false
                amount.setOnClickListener { openSplitEditor() }
                if (category.isFocusable) categoryBeforeSplit = category.text.toString()
                category.setText("split transaction")
                category.isEnabled = true
                category.isFocusable = false
                category.isFocusableInTouchMode = false
                category.isCursorVisible = false
                category.setOnClickListener { openSplitEditor() }
            } else {
                if (category.text.toString() == "split transaction") category.setText(categoryBeforeSplit)
                amount.isFocusable = true
                amount.isFocusableInTouchMode = true
                amount.isCursorVisible = true
                amount.setOnClickListener(null)
                category.isEnabled = true
                category.isFocusable = true
                category.isFocusableInTouchMode = true
                category.isCursorVisible = true
                category.setOnClickListener { category.showDropDown() }
            }
            splitSummary.text = if (splits.isEmpty()) {
                "No splits"
            } else {
                "${splits.size}/${HomeBankFlags.TXN_MAX_SPLIT} split lines - total ${formatDecimal(total)} - unassigned ${formatDecimal(remainder)}"
            }
            splitSummary.setTextColor(if (abs(remainder) < 0.005 || splits.isEmpty()) COLOR_MUTED else COLOR_EXPENSE)
        }
        configureAmountInput(amount) { updateSplitSummary() }

        val destinationRow = formRow("Destination", destinationInput)
        fun updateTransferCounterpartLabel() {
            val reversesDirection = (parseAmountInputOrNull(amount.text.toString()) ?: 0.0) < 0.0
            val accountIsTarget = transferShownFromTarget.xor(reversesDirection)
            (destinationRow.getChildAt(0) as? TextView)?.text = if (accountIsTarget) "Source" else "Destination"
        }
        openSplitEditor = {
            if (typePicker.selectedType == TxnType.TRANSFER) {
                toast("Transfers do not use splits")
            } else {
                showSplitEditor(
                    splits = splits,
                    summary = splitSummary,
                    targetAmount = { signedAmount() },
                    onChanged = { updateSplitSummary() },
                    onUseSplitTotal = { splitTotal ->
                        amount.setText(formatDecimal(abs(splitTotal)))
                        updateSplitSummary()
                    },
                    onCollapseSingleSplit = { line ->
                        category.setText(wallet.category(line.categoryKey)?.fullName.orEmpty())
                        memo.setText(mergeMemoText(memo.text.toString(), line.memo))
                        tags.setText(mergeTagText(tags.text.toString(), line.tag))
                    },
                    shouldWarnUncategorized = { shouldWarnAboutUncategorized(it) },
                )
            }
        }
        val amountWithSplit = inputWithIcon(amount, R.drawable.ic_split_homebank, "Splits") { openSplitEditor() } as LinearLayout
        val amountRow = formRow("Amount", amountWithSplit)
        val numberRow = formRow("Number", inputWithIcon(number, R.drawable.ic_search_homebank, "Fetch receipt") {
            showReceiptDialog(date, number, amount, payee, category, memo, tags, splits, splitSummary) { updateSplitSummary() }
        })

        box.addView(typePicker.view, matchWrap())
        box.addView(formRow("Date", inputWithIcon(date, R.drawable.ic_calendar_homebank, "Calendar") { showDatePicker(date) }))
        box.addView(amountRow)
        box.addView(formRow("Account", accountInput))
        box.addView(destinationRow)
        val paymentRow = formRow("Payment", payModeSpinner.spinner)
        box.addView(paymentRow)
        box.addView(numberRow)
        box.addView(formRow("Payee", payee))
        box.addView(formRow("Category", category))
        box.addView(formRow("Status", statusPicker.view))
        box.addView(formRow("Memo", memo))
        box.addView(formRow("Tags", tags))
        updateSplitSummary()

        typePicker.onChange = {
            val isTransfer = typePicker.selectedType == TxnType.TRANSFER
            destinationRow.visibility = if (isTransfer) View.VISIBLE else View.GONE
            paymentRow.visibility = if (isTransfer) View.GONE else View.VISIBLE
            amountWithSplit.getChildAt(1).visibility = if (isTransfer) View.GONE else View.VISIBLE
            if (isTransfer && splits.isNotEmpty()) splits.clear()
            updateSplitSummary()
            updateTransferCounterpartLabel()
        }
        destinationRow.visibility = if (typePicker.selectedType == TxnType.TRANSFER) View.VISIBLE else View.GONE
        paymentRow.visibility = if (typePicker.selectedType == TxnType.TRANSFER) View.GONE else View.VISIBLE
        amountWithSplit.getChildAt(1).visibility = if (typePicker.selectedType == TxnType.TRANSFER) View.GONE else View.VISIBLE
        amount.addTextChangedListener(simpleWatcher {
            updateSplitSummary()
            updateTransferCounterpartLabel()
        })
        updateTransferCounterpartLabel()

        val editorScroll = ScrollView(this).apply { addView(box) }
        val builder = dialogBuilder()
            .setTitle(if (inherit) "Inherit transaction" else if (editingExisting == null) "Add transaction" else "Edit transaction")
            .setView(editorScroll)
            .setNegativeButton(if (editingExisting == null) "Add & Keep" else "Cancel", null)
            .setPositiveButton(if (editingExisting == null) "Add" else "Save", null)
        if (editingExisting == null) {
            builder.setNeutralButton("Close", null)
        } else {
            builder.setNeutralButton("Delete", null)
        }
        val dialog = builder.create()

        fun editorFingerprint(): String = listOf(
            typePicker.selectedType,
            date.text.toString(),
            amount.text.toString(),
            accountInput.text.toString(),
            destinationInput.text.toString(),
            payModeSpinner.selectedKey(),
            number.text.toString(),
            payee.text.toString(),
            category.text.toString(),
            statusPicker.selectedKey,
            statusPicker.remind,
            memo.text.toString(),
            tags.text.toString(),
            splits.joinToString("|") { "${it.categoryKey}:${it.amount}:${it.memo}:${it.tag}" },
        ).joinToString("\u0001")
        val initialEditorFingerprint = editorFingerprint()

        fun save(closeAfter: Boolean) {
            if (walletWriteBlocked()) return
            val rawForWarning = parseAmountInputOrNull(amount.text.toString())
            val signedForWarning = rawForWarning?.let {
                if (typePicker.selectedType == TxnType.INCOME) abs(it) else -abs(it)
            }
            val splitsAreStructurallyValid =
                splits.isEmpty() || signedForWarning != null && abs(splits.sumOf { it.amount } - signedForWarning) < 0.005
            if (typePicker.selectedType != TxnType.TRANSFER && splitsAreStructurallyValid && shouldWarnAboutUncategorized(splits)) {
                val count = splits.count { it.categoryKey == 0 }
                dialogBuilder()
                    .setTitle("Splits without category")
                    .setMessage("$count split ${if (count == 1) "line has" else "lines have"} no category. Save anyway?")
                    .setNegativeButton("Stay here", null)
                    .setPositiveButton("Save anyway") { _, _ -> save(closeAfter) }
                    .show()
                return
            }
            runCatching {
                val type = typePicker.selectedType
                val rawAmount = parseAmountInput(amount.text.toString())
                val dateValue = parseDate(date.text.toString())
                var accountKey = accountKeyFromInput(wallet, accountInput, "Account")
                var destinationKey = if (type == TxnType.TRANSFER) accountKeyFromInput(wallet, destinationInput, "Destination") else 0
                val payeeKey = HomeBankXml.ensurePayee(wallet, payee.text.toString())?.key ?: 0
                val singleSplit = if (type != TxnType.TRANSFER) splits.singleOrNull() else null
                val categoryKey = when {
                    singleSplit != null -> singleSplit.categoryKey
                    type != TxnType.TRANSFER && splits.isNotEmpty() -> 0
                    else -> HomeBankXml.ensureCategory(wallet, category.text.toString())?.key ?: 0
                }
                val storedMemo = singleSplit?.let { mergeMemoText(memo.text.toString(), it.memo) } ?: memo.text.toString()
                val storedTags = mergeTagText(tags.text.toString(), singleSplit?.tag.orEmpty())
                val storedSplits = if (singleSplit == null) splits.toList() else emptyList()
                val status = statusPicker.selectedKey
                val payMode = if (type == TxnType.TRANSFER) HomeBankFlags.PAYMODE_NONE else payModeSpinner.selectedKey()

                if (type == TxnType.TRANSFER) {
                    if (transferShownFromTarget) {
                        val previousAccount = accountKey
                        accountKey = destinationKey
                        destinationKey = previousAccount
                    }
                    if (rawAmount < 0) {
                        val previousSource = accountKey
                        accountKey = destinationKey
                        destinationKey = previousSource
                    }
                    if (destinationKey == 0 || destinationKey == accountKey) error("Choose different source and destination accounts")
                    replaceExistingIfNeeded(editingExisting)
                    val pair = HomeBankXml.addTransferPair(
                        wallet = wallet,
                        fromAccountKey = accountKey,
                        toAccountKey = destinationKey,
                        amount = rawAmount,
                        date = dateValue,
                        memo = storedMemo,
                        number = number.text.toString(),
                        status = status,
                        payMode = payMode,
                        payeeKey = payeeKey,
                        categoryKey = categoryKey,
                        extraFlags = statusPicker.flagBits,
                        tags = storedTags,
                    )
                    if (editingExisting == null) {
                        pendingAdditions += ConflictJournal.createPending(pair.first)
                        pendingAdditions += ConflictJournal.createPending(pair.second)
                        addedOrdinals += pair.first.ordinal
                        addedOrdinals += pair.second.ordinal
                    } else {
                        dirtyOrdinals += pair.first.ordinal
                        dirtyOrdinals += pair.second.ordinal
                    }
                } else {
                    val signed = if (type == TxnType.INCOME) abs(rawAmount) else -abs(rawAmount)
                    if (splits.isNotEmpty() && abs(splits.sumOf { it.amount } - signed) >= 0.005) {
                        error("Split remainder must be 0.00 before saving")
                    }
                    val flags = (if (type == TxnType.INCOME) HomeBankFlags.OF_INCOME else 0) or statusPicker.flagBits
                    val txn = Transaction(
                        dateJulian = HomeBankDate.toJulianDay(dateValue),
                        amount = signed,
                        accountKey = accountKey,
                        payMode = payMode,
                        status = status,
                        flags = flags,
                        payeeKey = payeeKey,
                        categoryKey = categoryKey,
                        memo = storedMemo,
                        number = number.text.toString(),
                        tags = storedTags,
                        splits = storedSplits,
                    )
                    val storedTransactions = transactionsForTaggedSplits(txn)
                    if (editingExisting == null || storedTransactions.size > 1 || storedTransactions.firstOrNull() != txn) {
                        replaceExistingIfNeeded(editingExisting)
                        storedTransactions.forEach { item ->
                            val added = HomeBankXml.addTransaction(wallet, item)
                            pendingAdditions += ConflictJournal.createPending(added)
                            addedOrdinals += added.ordinal
                        }
                    } else {
                        val stored = replaceExistingIfNeeded(editingExisting, txn)
                        if (stored != null) dirtyOrdinals += stored.ordinal
                    }
                }
                wallet.withRecomputedBalances()
                markWalletChanged()
                if (!closeAfter) lastUncategorizedWarningFingerprint = null
                if (closeAfter) {
                    dialog.dismiss()
                    returnFromEditor()
                } else {
                    updateSplitSummary()
                    toast("Added")
                }
            }.onFailure { toast(it.message ?: "Unable to save transaction") }
        }

        dialog.setOnShowListener {
            configureDialogForIme(dialog, editorScroll, accountInput, destinationInput, payee, category, memo, tags)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { save(closeAfter = true) }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                if (editingExisting == null) save(closeAfter = false) else dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (editingExisting == null) {
                    dialog.dismiss()
                    returnFromEditor()
                } else {
                    if (walletWriteBlocked()) return@setOnClickListener
                    replaceExistingIfNeeded(editingExisting)
                    wallet.withRecomputedBalances()
                    markWalletChanged()
                    dialog.dismiss()
                    returnFromEditor()
                }
            }
            if (receiptCode != null) {
                showReceiptDialog(
                    date,
                    number,
                    amount,
                    payee,
                    category,
                    memo,
                    tags,
                    splits,
                    splitSummary,
                    initialReceiptText = receiptCode,
                    fetchImmediately = true,
                ) { updateSplitSummary() }
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP) {
                if (editorFingerprint() == initialEditorFingerprint) {
                    dialog.dismiss()
                    returnFromEditor()
                } else {
                    showUnsavedEditorDialog(
                        onDiscard = { dialog.dismiss(); returnFromEditor() },
                        onSave = { save(closeAfter = true) },
                    )
                }
            }
            true
        }
        dialog.show()
    }

    private fun transactionsForTaggedSplits(transaction: Transaction): List<Transaction> {
        val tagged = transaction.splits.filter { it.tag.isNotBlank() }
        if (tagged.isEmpty()) {
            return listOf(transaction.copy(splits = transaction.splits.map { it.copy(tag = "") }))
        }

        fun transactionFromLines(lines: List<SplitLine>, splitTags: String): Transaction {
            val amount = lines.sumOf { it.amount }
            val cleanLines = lines.map { it.copy(tag = "") }
            val mergedTags = mergeTagText(transaction.tags, splitTags)
            return if (cleanLines.size == 1) {
                val line = cleanLines.first()
                transaction.copy(
                    amount = amount,
                    categoryKey = line.categoryKey,
                    memo = mergeMemoText(transaction.memo, line.memo),
                    tags = mergedTags,
                    splits = emptyList(),
                )
            } else {
                transaction.copy(
                    amount = amount,
                    categoryKey = 0,
                    memo = transaction.memo,
                    tags = mergedTags,
                    splits = cleanLines,
                )
            }
        }

        val result = mutableListOf<Transaction>()
        val untagged = transaction.splits.filter { it.tag.isBlank() }
        if (untagged.isNotEmpty()) {
            result += transactionFromLines(untagged, "")
        }
        tagged.groupBy { mergeTagText(it.tag) }.forEach { (splitTags, lines) ->
            result += transactionFromLines(lines, splitTags)
        }
        return result
    }

    private fun replaceExistingIfNeeded(existing: Transaction?, replacement: Transaction? = null): Transaction? {
        val wallet = wallet ?: return null
        if (existing == null) return null
        return if (existing.isTransfer && existing.transferKey != 0) {
            wallet.transactions.filter { it.transferKey == existing.transferKey }.toList().forEach { HomeBankXml.deleteTransaction(wallet, it) }
            replacement?.let { HomeBankXml.addTransaction(wallet, it) }
        } else {
            if (replacement == null) {
                HomeBankXml.deleteTransaction(wallet, existing)
                null
            } else {
                HomeBankXml.updateTransaction(wallet, existing, replacement)
            }
        }
    }

    private fun showSplitEditor(
        splits: MutableList<SplitLine>,
        summary: TextView,
        targetAmount: () -> Double,
        onChanged: () -> Unit = {},
        onUseSplitTotal: ((Double) -> Unit)? = null,
        onCollapseSingleSplit: (SplitLine) -> Unit = {},
        shouldWarnUncategorized: (List<SplitLine>) -> Boolean,
    ) {
        val wallet = wallet ?: return
        val draftSplits = splits.map { it.copy() }.toMutableList()
        val initialDraftSplits = draftSplits.map { it.copy() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val splitScroll = ScrollView(this).apply { addView(box) }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val remainder = TextView(this).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
        }
        val uncategorized = TextView(this).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(16), 0, 0, 0)
        }
        val splitSummary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
            addView(remainder)
            addView(uncategorized)
        }
        lateinit var refreshSplits: () -> Unit
        var splitDialog: AlertDialog? = null
        var selectMode = false
        val selectedSplits = mutableSetOf<Int>()
        val selectAllButton = iconTextButton(R.drawable.ic_select_homebank, "Select all") {
            selectedSplits.clear()
            selectedSplits.addAll(draftSplits.indices)
            selectMode = selectedSplits.isNotEmpty()
            refreshSplits()
        }.apply { visibility = View.GONE }
        val selectedCategoryButton = iconTextButton(R.drawable.ic_hb_ope_edit, "Add/edit category for selected") {
            showSelectedSplitCategoryDialog(wallet, draftSplits, selectedSplits.toSet()) {
                refreshSplits()
            }
        }.apply { visibility = View.GONE }
        val selectedTagButton = iconTextButton(R.drawable.ic_hb_ope_edit, "Add tag to selected") {
            showSelectedSplitTagDialog(wallet, draftSplits, selectedSplits.toSet()) {
                refreshSplits()
            }
        }.apply { visibility = View.GONE }

        fun updateOuterSummary() {
            val total = splits.sumOf { it.amount }
            val diff = targetAmount() - total
            summary.text = if (splits.isEmpty()) {
                "No splits"
            } else {
                "${splits.size}/${HomeBankFlags.TXN_MAX_SPLIT} split lines - total ${formatDecimal(total)} - unassigned ${formatDecimal(diff)}"
            }
            summary.setTextColor(if (abs(diff) < 0.005 || splits.isEmpty()) COLOR_MUTED else COLOR_EXPENSE)
        }

        fun refresh(preservePosition: Boolean = false) {
            val oldScrollY = splitScroll.scrollY
            val anchorIndex = if (preservePosition) {
                val viewportBottom = oldScrollY + splitScroll.height - splitScroll.paddingBottom
                (0 until list.childCount).firstOrNull {
                    val row = list.getChildAt(it)
                    list.top + row.bottom > oldScrollY && list.top + row.top < viewportBottom
                }
            } else null
            val anchorOffset = anchorIndex?.let { oldScrollY - list.top - list.getChildAt(it).top }
            list.removeAllViews()
            selectedSplits.removeAll { it !in draftSplits.indices }
            if (selectedSplits.isEmpty()) selectMode = false
            val total = draftSplits.sumOf { it.amount }
            val diff = targetAmount() - total
            remainder.text = "Unassigned: ${formatDecimal(diff)}"
            remainder.setTextColor(if (abs(diff) < 0.005) COLOR_INCOME else COLOR_EXPENSE)
            val uncategorizedCount = draftSplits.count { it.categoryKey == 0 }
            uncategorized.text = "Uncategorized: $uncategorizedCount"
            uncategorized.setTextColor(if (uncategorizedCount == 0) COLOR_INCOME else COLOR_EXPENSE)
            selectAllButton.visibility = if (selectMode && draftSplits.isNotEmpty()) View.VISIBLE else View.GONE
            selectedCategoryButton.visibility = if (selectMode && selectedSplits.isNotEmpty()) View.VISIBLE else View.GONE
            selectedTagButton.visibility = if (selectMode && selectedSplits.isNotEmpty()) View.VISIBLE else View.GONE
            splitDialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.text =
                if (selectMode && selectedSplits.isNotEmpty()) "Delete selected" else "Delete all splits"
            if (draftSplits.isEmpty()) {
                list.addView(TextView(this).apply {
                    text = "No split lines"
                    setPadding(0, dp(12), 0, dp(12))
                    setTextColor(COLOR_MUTED)
                })
            } else {
                draftSplits.forEachIndexed { index, split ->
                    list.addView(splitRow(
                        wallet = wallet,
                        split = split,
                        index = index,
                        selectMode = selectMode,
                        isSelected = selectedSplits.contains(index),
                        onToggleSelected = {
                            if (!selectedSplits.add(index)) selectedSplits.remove(index)
                            if (selectedSplits.isEmpty()) selectMode = false
                            refresh(preservePosition = true)
                        },
                        onEdit = {
                            showSplitLineDialog(
                                existing = split,
                                defaultAmount = split.amount,
                                onDelete = {
                                    draftSplits.removeAt(index)
                                    refresh()
                                },
                            ) { replacement ->
                                draftSplits[index] = replacement
                                refresh()
                            }
                        },
                        onActions = {
                            showSplitLineActions(split, draftSplits, index, { refresh() }) {
                                selectMode = true
                                selectedSplits += index
                                refresh(preservePosition = splitScroll.scrollY > 0)
                            }
                        },
                    ))
                }
            }
            if (preservePosition) {
                splitScroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        view: View, left: Int, top: Int, right: Int, bottom: Int,
                        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                    ) {
                        view.removeOnLayoutChangeListener(this)
                        val anchor = anchorIndex?.let { list.getChildAt(it) }
                        val scrollY = if (anchor != null && anchorOffset != null) {
                            list.top + anchor.top + anchorOffset
                        } else oldScrollY
                        splitScroll.scrollTo(0, scrollY)
                    }
                })
            }
        }
        refreshSplits = { refresh() }

        box.addView(splitSummary)
        box.addView(selectAllButton, matchWrap())
        box.addView(selectedCategoryButton, matchWrap())
        box.addView(selectedTagButton, matchWrap())
        fun replaceReorderedSplits(reordered: List<SplitLine>, merging: Boolean = false) {
            val originalIndices = java.util.IdentityHashMap<SplitLine, Int>()
            draftSplits.forEachIndexed { index, line -> originalIndices[line] = index }
            val selectedCategories = if (merging) {
                selectedSplits.map { draftSplits[it].categoryKey }.toSet()
            } else {
                emptySet()
            }
            val newSelection = reordered.indices.filter { index ->
                val line = reordered[index]
                val originalIndex = originalIndices[line]
                if (originalIndex != null) originalIndex in selectedSplits
                else merging && line.categoryKey in selectedCategories
            }
            draftSplits.clear()
            draftSplits.addAll(reordered)
            selectedSplits.clear()
            selectedSplits.addAll(newSelection)
            refresh()
        }
        box.addView(iconTextButton(R.drawable.ic_sort_homebank, "Sort by category") {
            replaceReorderedSplits(SplitGrouping.sortByCategoryVolume(draftSplits))
        }, matchWrap())
        box.addView(iconTextButton(R.drawable.ic_settings_homebank, "Merge by category") {
            showMergeByCategoryDialog(wallet, draftSplits) { replaceReorderedSplits(it, merging = true) }
        }, matchWrap())
        box.addView(list)
        box.addView(primaryButton("Add split line") {
            if (draftSplits.size >= HomeBankFlags.TXN_MAX_SPLIT) {
                toast("HomeBank split limit is ${HomeBankFlags.TXN_MAX_SPLIT}")
            } else {
                val diff = targetAmount() - draftSplits.sumOf { it.amount }
                showSplitLineDialog(null, diff) { line ->
                    draftSplits += line
                    refresh()
                }
            }
        })
        refresh()
        fun commitDraft() {
            val singleSplit = draftSplits.singleOrNull()?.copy()
            splits.clear()
            if (singleSplit == null) splits.addAll(draftSplits.map { it.copy() })
            updateOuterSummary()
            onChanged()
            if (singleSplit != null) onCollapseSingleSplit(singleSplit)
        }

        fun requestSplitSave(dialog: AlertDialog): Boolean {
            val target = targetAmount()
            val splitTotal = draftSplits.sumOf { it.amount }
            val signedDiff = target - splitTotal
            val amountDiff = abs(target) - abs(splitTotal)
            val mismatch = abs(signedDiff) >= 0.005 || abs(amountDiff) >= 0.005
            val shownDiff = if (abs(amountDiff) >= 0.005) abs(amountDiff) else abs(signedDiff)
            return when {
                draftSplits.isNotEmpty() && mismatch -> {
        dialogBuilder()
                        .setTitle("Split total mismatch")
                        .setMessage("Split total differs by ${formatDecimal(shownDiff)}.")
                        .setNegativeButton("Stay here", null)
                        .setPositiveButton("Adjust transaction amount") { _, _ ->
                            onUseSplitTotal?.invoke(splitTotal)
                            commitDraft()
                            refresh()
                            dialog.dismiss()
                        }
                        .show()
                    false
                }
                draftSplits.any { it.categoryKey == 0 } && shouldWarnUncategorized(draftSplits) -> {
                    val count = draftSplits.count { it.categoryKey == 0 }
        dialogBuilder()
                        .setTitle("Splits without category")
                        .setMessage("$count split ${if (count == 1) "line has" else "lines have"} no category. Save anyway?")
                        .setNegativeButton("Stay here", null)
                        .setPositiveButton("Save anyway") { _, _ ->
                            commitDraft()
                            dialog.dismiss()
                        }
                        .show()
                    false
                }
                else -> {
                    commitDraft()
                    true
                }
            }
        }
        val dialog = dialogBuilder()
            .setTitle("Split transaction")
            .setView(splitScroll)
            .setNeutralButton("Delete all splits", null)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .show()
        splitDialog = dialog
        configureDialogForIme(dialog, splitScroll)
        refresh()
        dialog.setCanceledOnTouchOutside(false)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (requestSplitSave(dialog)) dialog.dismiss()
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            if (selectMode && selectedSplits.isNotEmpty()) {
                selectedSplits.sortedDescending().forEach { index ->
                    if (index in draftSplits.indices) draftSplits.removeAt(index)
                }
                selectedSplits.clear()
                selectMode = false
                refresh()
            } else {
                draftSplits.clear()
                commitDraft()
                dialog.dismiss()
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP) {
                when {
                    selectMode -> {
                        selectedSplits.clear()
                        selectMode = false
                        refresh(preservePosition = true)
                    }
                    draftSplits == initialDraftSplits -> dialog.dismiss()
                    else -> showUnsavedEditorDialog(
                        onDiscard = { dialog.dismiss() },
                        onSave = { if (requestSplitSave(dialog)) dialog.dismiss() },
                    )
                }
            }
            true
        }
    }

    private fun splitRow(
        wallet: HomeBankWallet,
        split: SplitLine,
        index: Int,
        selectMode: Boolean,
        isSelected: Boolean,
        onToggleSelected: () -> Unit,
        onEdit: () -> Unit,
        onActions: () -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            setBackgroundColor(if (isSelected) COLOR_SELECTED else COLOR_SURFACE)
            setOnClickListener {
                if (selectMode) onToggleSelected() else onEdit()
            }
            setOnLongClickListener {
                if (selectMode) onToggleSelected() else onActions()
                true
            }
        }
        val headline = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        headline.addView(ImageView(this).apply {
            val hasCategory = split.categoryKey != 0
            setImageResource(if (hasCategory) R.drawable.ic_split_category_known else R.drawable.ic_split_category_unknown)
            contentDescription = if (hasCategory) "Category assigned" else "Category missing"
        }, LinearLayout.LayoutParams(dp(18), dp(18)))
        headline.addView(TextView(this).apply {
            val marker = if (isSelected) "[x] " else if (selectMode) "[ ] " else ""
            val category = wallet.category(split.categoryKey)?.fullName ?: "Uncategorized"
            text = "$marker${index + 1}. $category    ${formatDecimal(split.amount)}"
            textSize = 14f
            setTextColor(if (split.amount < 0) COLOR_EXPENSE else COLOR_INCOME)
            setPadding(dp(6), 0, 0, 0)
        })
        row.addView(headline)
        if (split.memo.isNotBlank()) {
            row.addView(TextView(this).apply {
                text = split.memo
                textSize = 12f
                setTextColor(COLOR_MUTED)
                setPadding(dp(8), 0, dp(8), dp(2))
            })
        }
        if (split.tag.isNotBlank()) {
            row.addView(TextView(this).apply {
                text = "Tag: ${split.tag}"
                textSize = 12f
                setTextColor(COLOR_MUTED)
                setPadding(dp(8), 0, dp(8), dp(2))
            })
        }
        return row
    }

    private fun showSelectedSplitCategoryDialog(
        wallet: HomeBankWallet,
        splits: MutableList<SplitLine>,
        indices: Set<Int>,
        refresh: () -> Unit,
    ) {
        val selected = indices.sorted().filter { it in splits.indices }
        if (selected.isEmpty()) return toast("No split lines selected")
        val keys = selected.map { splits[it].categoryKey }.distinct()
        val initial = if (keys.size == 1) wallet.category(keys.single())?.fullName.orEmpty() else ""
        val category = autoInput("Category", initial, wallet.offeredCategories().map { it.fullName })
        dialogBuilder()
            .setTitle("Category for selected")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(6), dp(12), dp(6))
                addView(formRow("Category", category))
            })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ ->
                if (walletWriteBlocked()) return@setPositiveButton
                val categoryKey = HomeBankXml.ensureCategory(wallet, category.text.toString())?.key ?: 0
                selected.forEach { index ->
                    splits[index] = splits[index].copy(categoryKey = categoryKey)
                }
                refresh()
            }
            .show()
    }

    private fun showSelectedSplitTagDialog(
        wallet: HomeBankWallet,
        splits: MutableList<SplitLine>,
        indices: Set<Int>,
        refresh: () -> Unit,
    ) {
        val selected = indices.sorted().filter { it in splits.indices }
        if (selected.isEmpty()) return toast("No split lines selected")
        val tag = autoInput("Tag", "", tagSuggestions(wallet))
        dialogBuilder()
            .setTitle("Add tag to selected")
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(6), dp(12), dp(6))
                addView(formRow("Tag", tag))
            })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                val addedTags = mergeTagText(tag.text.toString())
                if (addedTags.isNotBlank()) {
                    selected.forEach { index ->
                        splits[index] = splits[index].copy(tag = mergeTagText(splits[index].tag, addedTags))
                    }
                    refresh()
                }
            }
            .show()
    }

    private fun showMergeByCategoryDialog(wallet: HomeBankWallet, splits: List<SplitLine>, onMerge: (List<SplitLine>) -> Unit) {
        val categoryKeys = splits
            .filter { it.categoryKey != 0 }
            .groupBy { it.categoryKey }
            .filter { (_, lines) -> lines.size > 1 }
            .keys
            .toList()
        if (categoryKeys.isEmpty()) return toast("No known categories to merge")
        val labels = listOf("All known categories") + categoryKeys.map { key -> wallet.category(key)?.fullName ?: "Category $key" }
        dialogBuilder()
            .setTitle("Merge by category")
            .setItems(labels.toTypedArray()) { _, which ->
                val selected = if (which == 0) null else setOf(categoryKeys[which - 1])
                onMerge(SplitGrouping.mergeKnownCategories(splits, selected))
            }
            .show()
    }

    private fun showSplitLineActions(
        split: SplitLine,
        splits: MutableList<SplitLine>,
        index: Int,
        refresh: () -> Unit,
        select: () -> Unit,
    ) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        lateinit var dialog: AlertDialog
        fun action(icon: Int, label: String, enabled: Boolean = true, block: () -> Unit) {
            box.addView(iconTextButton(icon, label) {
                dialog.dismiss()
                block()
            }.apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.35f
            }, matchWrap())
        }
        action(R.drawable.ic_select_homebank, "Select") {
            select()
        }
        action(R.drawable.ic_hb_ope_edit, "Edit split line") {
            showSplitLineDialog(
                existing = split,
                defaultAmount = split.amount,
                onDelete = {
                    splits.removeAt(index)
                    refresh()
                },
            ) { replacement ->
                splits[index] = replacement
                refresh()
            }
        }
        action(R.drawable.ic_hb_go_up, "Move up", index > 0) {
            val item = splits.removeAt(index)
            splits.add(index - 1, item)
            refresh()
        }
        action(R.drawable.ic_hb_go_down, "Move down", index < splits.lastIndex) {
            val item = splits.removeAt(index)
            splits.add(index + 1, item)
            refresh()
        }
        action(R.drawable.ic_hb_ope_delete, "Delete split line") {
            splits.removeAt(index)
            refresh()
        }
        dialog = dialogBuilder()
            .setTitle("Split line")
            .setView(box)
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSplitLineDialog(
        existing: SplitLine?,
        defaultAmount: Double,
        onDelete: (() -> Unit)? = null,
        onSave: (SplitLine) -> Unit,
    ) {
        val wallet = wallet ?: return
        val category = autoInput("Category", wallet.category(existing?.categoryKey ?: 0)?.fullName.orEmpty(), wallet.offeredCategories().map { it.fullName })
        val amount = input("Amount", existing?.amount?.let { formatDecimal(it) } ?: formatDecimal(defaultAmount))
        configureAmountInput(amount)
        val memo = input("Memo", existing?.memo.orEmpty())
        val tag = autoInput("Tag", existing?.tag.orEmpty(), tagSuggestions(wallet))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(formRow("Category", category))
            addView(formRow("Amount", amount))
            addView(formRow("Memo", memo))
            addView(formRow("Tag", tag))
        }
        fun splitLineFingerprint(): String = listOf(
            category.text.toString(),
            amount.text.toString(),
            memo.text.toString(),
            tag.text.toString(),
        ).joinToString("\u0001")
        val initialFingerprint = splitLineFingerprint()
        val splitLineScroll = ScrollView(this).apply { addView(box) }
        val builder = dialogBuilder()
            .setTitle(if (existing == null) "Add split line" else "Edit split line")
            .setView(splitLineScroll)
            .setPositiveButton("Save", null)
        if (existing != null && onDelete != null) {
            builder
                .setNeutralButton("Delete") { _, _ -> onDelete() }
                .setNegativeButton("Cancel", null)
        } else {
            builder.setNegativeButton("Cancel", null)
        }
        val dialog = builder.create()
        fun saveSplitLine() {
            if (walletWriteBlocked()) return
            runCatching {
                val categoryKey = HomeBankXml.ensureCategory(wallet, category.text.toString())?.key ?: 0
                val value = parseAmountInput(amount.text.toString())
                onSave(SplitLine(categoryKey, value, memo.text.toString(), mergeTagText(tag.text.toString())))
                dialog.dismiss()
            }.onFailure { toast(it.message ?: "Invalid split line") }
        }
        dialog.setOnShowListener {
            configureDialogForIme(dialog, splitLineScroll, category, tag)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { saveSplitLine() }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP) {
                if (splitLineFingerprint() == initialFingerprint) {
                    dialog.dismiss()
                } else {
                    showUnsavedEditorDialog(
                        onDiscard = { dialog.dismiss() },
                        onSave = { saveSplitLine() },
                    )
                }
            }
            true
        }
        dialog.show()
    }

    private fun showReceiptDialog(
        date: EditText,
        number: EditText,
        amount: EditText,
        payeeInput: AutoCompleteTextView,
        categoryInput: AutoCompleteTextView,
        memoInput: AutoCompleteTextView,
        tagsInput: AutoCompleteTextView,
        splits: MutableList<SplitLine>,
        splitSummary: TextView,
        initialReceiptText: String = number.text.toString(),
        fetchImmediately: Boolean = false,
        onChanged: () -> Unit,
    ) {
        val wallet = wallet ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val receiptText = input("Receipt ID or QR text", initialReceiptText)
        val autoCategories = CheckBox(this).apply {
            text = "Auto categories from same payee history"
            isChecked = true
        }
        val mergeCategories = CheckBox(this).apply {
            text = "Merge items by category"
            isChecked = false
        }
        box.addView(receiptText)
        box.addView(horizontalWeighted(
            iconTextButton(R.drawable.ic_camera_homebank, "Scan QR") {
                scanQr { receiptText.setText(it) }
            },
            iconTextButton(R.drawable.ic_search_homebank, "Fetch") { },
        ))
        box.addView(autoCategories)
        box.addView(mergeCategories)
        val dialog = dialogBuilder()
            .setTitle("Fetch receipt")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Fetch", null)
            .create()

        fun fetch() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            Thread {
                runCatching {
                    val normalizedReceiptId = EkasaClient.parseReceiptIdOrNull(receiptText.text.toString())
                        ?: error("This QR code is not an eKasa receipt. Try the other QR code.")
                    val draft = EkasaClient().fetchByReceiptId(normalizedReceiptId)
                    val effectivePayee = payeeInput.text.toString().ifBlank { draft.payeeName }
                    val payeeKey = findPayeeKey(wallet, effectivePayee)
                    val items = if (autoCategories.isChecked) SplitGrouping.applyAutoCategories(wallet, payeeKey, draft.items) else draft.items
                    val mode = if (mergeCategories.isChecked) ReceiptSplitMode.MERGE_BY_CATEGORY else ReceiptSplitMode.ITEM_LINES
                    val plan = SplitGrouping.createPlan(draft, items, mode)
                    runOnUiThread {
                        receiptText.setText(normalizedReceiptId)
                        date.setText(formatDate(draft.issuedAt.toLocalDate()))
                        number.setText(draft.receiptId)
                        amount.setText("%.2f".format(Locale.US, draft.totalAmount))
                        if (payeeInput.text.isBlank()) payeeInput.setText(draft.payeeName)
                        splits.clear()
                        if (plan.lines.size == 1) {
                            val line = plan.lines.first()
                            if (line.categoryKey != 0) {
                                categoryInput.setText(wallet.category(line.categoryKey)?.fullName.orEmpty())
                            }
                            memoInput.setText(mergeMemoText(memoInput.text.toString(), line.memo))
                            tagsInput.setText(mergeTagText(tagsInput.text.toString(), line.tag))
                        } else {
                            splits.addAll(plan.lines)
                        }
                        val total = splits.sumOf { it.amount }
                        splitSummary.text = "${splits.size}/${HomeBankFlags.TXN_MAX_SPLIT} split lines - total ${formatDecimal(total)} - unassigned ${formatDecimal(-abs(draft.totalAmount) - total)}"
                        splitSummary.setTextColor(if (plan.lines.size <= HomeBankFlags.TXN_MAX_SPLIT) COLOR_MUTED else COLOR_EXPENSE)
                        onChanged()
                        if (plan.warnings.isNotEmpty()) toast(plan.warnings.joinToString("\n"))
                        dialog.dismiss()
                    }
                }.onFailure { error ->
                    runOnUiThread {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        toast(error.message ?: "Receipt fetch failed")
                    }
                }
            }.start()
        }

        dialog.setOnShowListener {
            val fetchInline = (box.getChildAt(1) as LinearLayout).getChildAt(1)
            fetchInline.setOnClickListener { fetch() }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { fetch() }
            if (fetchImmediately) fetch()
        }
        dialog.show()
    }

    private fun scanReceipt(accountHint: Int?) {
        scanQr { qrText ->
            val receiptId = EkasaClient.parseReceiptIdOrNull(qrText)
            if (receiptId == null) {
                toast("This QR code is not an eKasa receipt. Try the other QR code.")
            } else {
                showTransactionEditor(null, accountHint, receiptCode = receiptId)
            }
        }
    }

    private fun scanQr(onResult: (String) -> Unit) {
        pendingQrResult = onResult
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_SCAN_CAMERA)
            return
        }
        startQrScanner()
    }

    private fun startQrScanner() {
        runCatching {
            IntentIntegrator(this)
                .setCaptureActivity(HomebankCaptureActivity::class.java)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("Scan receipt QR code")
                .setBeepEnabled(false)
                .setOrientationLocked(false)
                .initiateScan()
        }.onFailure {
            pendingQrResult = null
            toast("Camera scanner could not start. Enter the receipt code manually.")
        }
    }

    private fun authenticateApp(onUnlocked: () -> Unit) {
        if (!prefAppLock() || (appUnlocked && !authenticationExpired())) {
            onUnlocked()
            return
        }
        appUnlocked = false
        pendingUnlockAction = onUnlocked
        if (authInProgress) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            startBiometricAuth()
        } else {
            startDeviceCredentialAuth()
        }
    }

    private fun startBiometricAuth() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return startDeviceCredentialAuth()
        authInProgress = true
        val executor = mainExecutor
        runCatching {
            BiometricPrompt.Builder(this)
                .setTitle("Unlock Homebank Logger")
                .setSubtitle("Authenticate to access your HomeBank file")
                .setNegativeButton("Use screen lock", executor) { _, _ ->
                    authInProgress = false
                    startDeviceCredentialAuth()
                }
                .build()
                .authenticate(CancellationSignal(), executor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        authInProgress = false
                        completeAppUnlock()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        authInProgress = false
                        if (canUseDeviceCredential()) {
                            startDeviceCredentialAuth()
                        } else {
                            renderLockScreen()
                            toast(errString?.toString() ?: "Authentication failed")
                        }
                    }
                })
        }.onFailure {
            authInProgress = false
            startDeviceCredentialAuth()
        }
    }

    private fun startDeviceCredentialAuth() {
        val keyguard = getSystemService(KeyguardManager::class.java)
        val intent = keyguard
            ?.takeIf { it.isDeviceSecure }
            ?.createConfirmDeviceCredentialIntent("Unlock Homebank Logger", "Authenticate to access your HomeBank file")
        if (intent == null) {
            authInProgress = false
            prefs.edit().putBoolean(PREF_APP_LOCK, false).apply()
            appUnlocked = true
            toast("Set up a screen lock to use app protection")
            completeAppUnlock()
            return
        }
        authInProgress = true
        startActivityForResult(intent, REQ_APP_AUTH)
    }

    private fun canUseDeviceCredential(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    private fun completeAppUnlock() {
        appUnlocked = true
        backgroundedAtElapsed = 0L
        authInProgress = false
        val action = pendingUnlockAction
        pendingUnlockAction = null
        action?.invoke()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SCAN_CAMERA) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startQrScanner()
            } else {
                pendingQrResult = null
                toast("Camera permission is required to scan QR codes")
            }
        }
    }

    private fun showSettingsDialog() {
        val hidden = hiddenPaymentModes().toMutableSet()
        val typeId = View.generateViewId()
        val groupId = View.generateViewId()
        val institutionId = View.generateViewId()
        val groupPicker = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(RadioButton(context).apply {
                id = typeId
                text = "Group accounts by type"
                setTextColor(COLOR_TEXT)
            })
            addView(RadioButton(context).apply {
                id = groupId
                text = "Group accounts by group"
                setTextColor(COLOR_TEXT)
            })
            addView(RadioButton(context).apply {
                id = institutionId
                text = "Group accounts by institution"
                setTextColor(COLOR_TEXT)
            })
            check(when (accountGroupBy) {
                GroupBy.TYPE -> typeId
                GroupBy.GROUP -> groupId
                GroupBy.INSTITUTION -> institutionId
            })
        }
        val showInactive = CheckBox(this).apply {
            text = "Show inactive accounts"
            isChecked = showInactiveAccounts
            setTextColor(COLOR_TEXT)
        }
        val showDetails = CheckBox(this).apply {
            text = "Show reconciled, cleared and future balances"
            isChecked = showAccountDetails
            setTextColor(COLOR_TEXT)
        }
        val followDeviceTheme = CheckBox(this).apply {
            text = "Follow device day/night mode"
            isChecked = followSystemTheme
            setTextColor(COLOR_TEXT)
        }
        val appLock = CheckBox(this).apply {
            text = "Require biometric unlock"
            isChecked = prefAppLock()
            setTextColor(COLOR_TEXT)
        }
        val unlockValidity = input("Minutes", prefUnlockValidityMinutes().toString()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val autocomplete = CheckBox(this).apply {
            text = "Autocomplete memo and tags"
            isChecked = prefAutocompleteHistory()
            setTextColor(COLOR_TEXT)
        }
        val lookbackDays = input("History days, 0 disables", prefHistoryDays().toString())
        lookbackDays.inputType = InputType.TYPE_CLASS_NUMBER
        val modes = configurablePaymentOptions()
        val shown = modes.map { it.first.toString() }.filterNot { hidden.contains(it) }.toMutableSet()
        val paymentModesText = TextView(this).apply {
            setTextColor(COLOR_MUTED)
            text = shownModesLabel(shown)
            setPadding(0, dp(8), 0, dp(8))
        }
        val chooseModes = primaryButton("Show payment modes") {
            showPaymentModesDialog(modes, shown) {
                paymentModesText.text = shownModesLabel(shown)
            }
        }
        val readmeButton = primaryButton("About / README") {
            showReadmeDialog()
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
            addView(primaryButton("Sync folder access") { requestSyncFolderAccess() })
            addView(TextView(context).apply {
                text = "Accounts"
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
                setPadding(0, 0, 0, dp(4))
            })
            addView(groupPicker)
            addView(showInactive)
            addView(showDetails)
            addView(TextView(context).apply {
                text = "Display"
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
                setPadding(0, dp(12), 0, dp(4))
            })
            addView(followDeviceTheme)
            addView(TextView(context).apply {
                text = "Security"
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
                setPadding(0, dp(12), 0, dp(4))
            })
            addView(appLock)
            addView(formRow("Unlock validity (minutes)", unlockValidity))
            addView(TextView(context).apply {
                text = "Transaction editor"
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
                setPadding(0, dp(12), 0, dp(4))
            })
            addView(autocomplete)
            addView(formRow("Lookback", lookbackDays))
            addView(chooseModes)
            addView(paymentModesText)
            addView(readmeButton)
        }
        dialogBuilder()
            .setTitle("Settings")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val wasLocked = prefAppLock()
                val returnScreen = screen
                val returnAccount = currentAccountFilter
                val accountLayoutChanged = showAccountDetails != showDetails.isChecked
                accountGroupBy = when (groupPicker.checkedRadioButtonId) {
                    typeId -> GroupBy.TYPE
                    institutionId -> GroupBy.INSTITUTION
                    else -> GroupBy.GROUP
                }
                showInactiveAccounts = showInactive.isChecked
                showAccountDetails = showDetails.isChecked
                if (accountLayoutChanged) resetResizableColumns("accounts:")
                followSystemTheme = followDeviceTheme.isChecked
                if (followSystemTheme) nightMode = deviceNightMode()
                prefs.edit()
                    .putBoolean(PREF_APP_LOCK, appLock.isChecked)
                    .putInt(PREF_UNLOCK_VALIDITY_MINUTES, unlockValidity.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 5)
                    .putBoolean(PREF_AUTOCOMPLETE, autocomplete.isChecked)
                    .putInt(PREF_HISTORY_DAYS, lookbackDays.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 365)
                    .putBoolean(PREF_FOLLOW_SYSTEM_THEME, followSystemTheme)
                    .putBoolean(PREF_NIGHT_MODE, nightMode)
                    .putStringSet(PREF_HIDDEN_PAYMENT_MODES, modes.map { it.first.toString() }.filterNot { shown.contains(it) }.toSet())
                    .apply()
                applySystemColors()
                if (appLock.isChecked && !wasLocked) {
                    appUnlocked = false
                    renderLockScreen()
                    authenticateApp {
                        if (returnScreen == Screen.ACCOUNTS) renderAccounts() else renderTransactions(returnAccount)
                    }
                } else {
                    if (!appLock.isChecked) appUnlocked = true
                    if (returnScreen == Screen.ACCOUNTS) renderAccounts() else renderTransactions(returnAccount)
                }
            }
            .show()
    }

    private fun showReadmeDialog() {
        val readme = resources.openRawResource(R.raw.readme).bufferedReader().use { it.readText() }
        val text = TextView(this).apply {
            setText(readme)
            textSize = 14f
            setTextColor(COLOR_TEXT)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        dialogBuilder()
            .setTitle("README")
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("OK", null)
            .show()
    }

    private fun requestSyncFolderAccess(openAfterGrant: Boolean = false) {
        openFileAfterFolderGrant = openAfterGrant
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                prefs.getString(PREF_SYNC_FOLDER, null)?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(it)) }
            }
        }
        startActivityForResult(intent, REQ_SYNC_FOLDER)
    }

    private fun syncFolderFiles(tree: Uri): List<Pair<String, Uri>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return contentResolver.query(children, projection, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    if (cursor.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) {
                        add(cursor.getString(1) to DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)))
                    }
                }
            }
        } ?: error("Cannot read sync folder")
    }

    private fun bindFileToSyncFolder(uri: Uri) {
        val tree = prefs.getString(PREF_SYNC_FOLDER, null)?.let(Uri::parse) ?: return
        if (prefs.getString(PREF_BOUND_FILE_URI, null) == uri.toString() &&
            prefs.getString(PREF_BOUND_FOLDER, null) == tree.toString() &&
            prefs.getString(PREF_BOUND_FILE_NAME, null) != null
        ) return
        runCatching {
            val fileId = DocumentsContract.getDocumentId(uri)
            val entry = syncFolderFiles(tree).singleOrNull { (_, candidate) ->
                candidate.authority == uri.authority && DocumentsContract.getDocumentId(candidate) == fileId
            }
            prefs.edit().apply {
                if (entry != null) {
                    putString(PREF_BOUND_FILE_URI, uri.toString())
                    putString(PREF_BOUND_FILE_NAME, entry.first)
                    putString(PREF_BOUND_FOLDER, tree.toString())
                } else {
                    remove(PREF_BOUND_FILE_URI)
                    remove(PREF_BOUND_FILE_NAME)
                    remove(PREF_BOUND_FOLDER)
                }
            }.apply()
        }.onFailure { toast("Cannot link file to sync folder. Grant access to its containing folder.") }
    }

    private fun resolveSyncedFile(uri: Uri): Uri {
        if (prefs.getString(PREF_BOUND_FILE_URI, null) != uri.toString()) return uri
        val folder = prefs.getString(PREF_BOUND_FOLDER, null) ?: return uri
        val name = prefs.getString(PREF_BOUND_FILE_NAME, null) ?: return uri
        val matches = syncFolderFiles(Uri.parse(folder)).filter { it.first == name }
        check(matches.size == 1) {
            if (matches.isEmpty()) "File $name is missing from the sync folder. Wait for Syncthing and retry."
            else "More than one file named $name exists in the sync folder"
        }
        val resolved = matches.single().second
        if (resolved != uri) {
            // Rebinding changes document identity, never the saved content hash used for conflict checks.
            if (fileUri == uri) fileUri = resolved
            openedSnapshot = openedSnapshot?.let { snapshot ->
                if (snapshot.uri == uri.toString()) snapshot.copy(uri = resolved.toString()) else snapshot
            }
            val editor = prefs.edit().putString(PREF_BOUND_FILE_URI, resolved.toString())
            if (prefs.getString(PREF_LAST_URI, null) == uri.toString()) editor.putString(PREF_LAST_URI, resolved.toString())
            if (prefs.getString(PREF_RECOVERY_URI, null) == uri.toString()) editor.putString(PREF_RECOVERY_URI, resolved.toString())
            editor.commit()
        }
        return resolved
    }

    private fun openFile() {
        if (prefs.getString(PREF_SYNC_FOLDER, null) == null) {
            requestSyncFolderAccess(openAfterGrant = true)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/xml", "text/xml", "application/octet-stream"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                prefs.getString(PREF_SYNC_FOLDER, null)?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(it)) }
            }
        }
        startActivityForResult(intent, REQ_OPEN_XHB)
    }

    private fun openFileWithUnsavedCheck() {
        if (walletWriteBlocked()) return
        if (!hasUnsavedChanges) return openFile()
        showUnsavedChangesDialog(
            title = "Open another file?",
            saveAction = { saveWallet { openFile() } },
            discardAction = { discardUnsavedChanges { openFile() } },
        )
    }

    private fun tryLoadLastWallet(): Boolean {
        val text = prefs.getString(PREF_LAST_URI, null) ?: return false
        return runCatching {
            loadWallet(Uri.parse(text), quiet = true)
            true
        }.getOrDefault(false)
    }

    private var walletLoadInProgress = false

    private fun previewCacheFile() = android.util.AtomicFile(File(cacheDir, "wallet-preview.bin"))

    private fun readWalletPreview(snapshot: FileSnapshot): HomeBankWallet? =
        synchronized(WalletPreviewCache) {
            runCatching {
                DataInputStream(previewCacheFile().openRead().buffered()).use { WalletPreviewCache.read(it, snapshot) }
            }.getOrNull()
        }

    private fun writeWalletPreview(snapshot: FileSnapshot, wallet: HomeBankWallet, accounts: List<Account> = wallet.accounts) {
        synchronized(WalletPreviewCache) {
            runCatching {
                val file = previewCacheFile()
                val stream = file.startWrite()
                try {
                    val out = DataOutputStream(stream.buffered())
                    WalletPreviewCache.write(out, snapshot, wallet, accounts)
                    out.flush()
                    file.finishWrite(stream)
                } catch (error: Exception) {
                    file.failWrite(stream)
                    throw error
                }
            }
        }
    }

    private fun showOpenedWallet(uri: Uri, loadedWallet: HomeBankWallet, modified: Long?, snapshot: FileSnapshot, fingerprint: String?) {
        fileUri = uri
        bindFileToSyncFolder(uri)
        lastSavedAtMillis = modified
        openedSnapshot = snapshot
        canCheckCurrentFileConflicts = true
        wallet = loadedWallet
        savedWalletState = fingerprint
        hasUnsavedChanges = false
        pendingAdditions.clear()
        addedOrdinals.clear()
        dirtyOrdinals.clear()
        txnFilterText = ""
        txnFilterFrom = ""
        txnFilterTo = ""
        prefs.edit().putString(PREF_LAST_URI, uri.toString()).apply()
        if (loadedWallet.hasDocument && hasRecoveryFor(uri)) showRecoveryDialog(uri, loadedWallet)
        else renderAccounts()
    }

    private inline fun <T> timedWalletStep(step: String, action: () -> T): T {
        val start = android.os.SystemClock.elapsedRealtime()
        try {
            return action()
        } finally {
            android.util.Log.d("WalletTiming", "$step: ${android.os.SystemClock.elapsedRealtime() - start} ms")
        }
    }

    private fun loadWallet(requestedUri: Uri, quiet: Boolean = false) {
        if (walletLoadInProgress) return
        walletLoadInProgress = true
        val progress = dialogBuilder().setMessage("Opening file...").setCancelable(false).show()
        Thread {
            var preview: HomeBankWallet? = null
            val result = runCatching {
                val uri = timedWalletStep("open.resolve") { resolveSyncedFile(requestedUri) }
                val bytes = timedWalletStep("open.read") {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot read file")
                }
                val modified = queryLastModified(uri)
                val snapshot = ConflictJournal.snapshot(uri.toString(), bytes)
                if (!hasRecoveryFor(uri)) {
                    preview = timedWalletStep("open.previewCache") { readWalletPreview(snapshot) }
                    preview?.let { cached ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            progress.dismiss()
                            showOpenedWallet(uri, cached, modified, snapshot, null)
                        }
                    }
                }
                val loadedWallet = timedWalletStep("open.parse") { HomeBankXml.parse(bytes.toString(Charsets.UTF_8)) }
                val fingerprint = timedWalletStep("open.fingerprint") { HomeBankXml.stateFingerprint(loadedWallet) }
                if (preview == null) writeWalletPreview(snapshot, loadedWallet)
                Triple(uri, loadedWallet, Triple(modified, snapshot, fingerprint))
            }
            runOnUiThread {
                walletLoadInProgress = false
                progress.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                runCatching {
                    val (uri, loadedWallet, metadata) = result.getOrThrow()
                    val cached = preview
                    if (cached != null && wallet === cached) {
                        cached.attachDocument(loadedWallet)
                        savedWalletState = metadata.third
                    } else {
                        showOpenedWallet(uri, loadedWallet, metadata.first, metadata.second, metadata.third)
                    }
                }.onFailure {
                    if (preview != null && wallet === preview) {
                        wallet = null
                        renderOpenScreen()
                        toast(it.message ?: "Cannot prepare the opened file")
                    } else if (!quiet) toast(it.message ?: "Cannot open file")
                    else renderOpenScreen()
                }
            }
        }.start()
    }

    private fun showRecoveryDialog(uri: Uri, loadedWallet: HomeBankWallet) {
        val generation = recoveryGeneration.get()
        val progress = dialogBuilder().setMessage("Reading recovery copy...").setCancelable(false).show()
        recoveryExecutor.execute {
            val result = runCatching {
                timedWalletStep("open.recovery") {
                    val bytes = recoveryFile().readBytes()
                    val recoveredWallet = HomeBankXml.parse(bytes.toString(Charsets.UTF_8))
                    val fingerprint = HomeBankXml.stateFingerprint(recoveredWallet)
                    PreparedRecovery(recoveredWallet, generation, fingerprint, bytes)
                }
            }
            runOnUiThread {
                progress.dismiss()
                if (isFinishing || isDestroyed || wallet !== loadedWallet || generation != recoveryGeneration.get()) return@runOnUiThread
                result.onSuccess { showRecoveryChoice(uri, loadedWallet, it) }.onFailure {
                    clearRecovery()
                    renderAccounts()
                    toast("The recovery copy was damaged and could not be restored")
                }
            }
        }
    }

    private fun showRecoveryChoice(uri: Uri, loadedWallet: HomeBankWallet, recovery: PreparedRecovery) {
        dialogBuilder()
            .setTitle("Unsaved changes found")
            .setMessage("Homebank Logger recovered changes that were not saved to the opened file.")
            .setNegativeButton("Discard") { _, _ ->
                clearRecovery()
                wallet = loadedWallet
                hasUnsavedChanges = false
                renderAccounts()
            }
            .setPositiveButton("Restore unsaved") { _, _ ->
                wallet = recovery.wallet.withRecomputedBalances()
                preparedRecovery = recovery
                hasUnsavedChanges = true
                restoreRecoveryMetadata(recovery.wallet, uri)
                renderAccounts()
            }
            .setCancelable(false)
            .show()
    }

    private fun hasRecoveryFor(uri: Uri): Boolean =
        recoveryFile().isFile && prefs.getString(PREF_RECOVERY_URI, null) == uri.toString()

    private fun restoreRecoveryMetadata(recoveredWallet: HomeBankWallet, uri: Uri) {
        addedOrdinals.clear()
        addedOrdinals += prefs.getStringSet(PREF_RECOVERY_ADDED, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }
        dirtyOrdinals.clear()
        dirtyOrdinals += prefs.getStringSet(PREF_RECOVERY_DIRTY, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }
        pendingAdditions.clear()
        recoveredWallet.transactions
            .filter { it.ordinal in addedOrdinals }
            .forEach { pendingAdditions += ConflictJournal.createPending(it) }
        val byteCount = prefs.getLong(PREF_RECOVERY_SOURCE_SIZE, -1L)
        val sha256 = prefs.getString(PREF_RECOVERY_SOURCE_HASH, null)
        if (byteCount >= 0 && !sha256.isNullOrBlank()) {
            openedSnapshot = FileSnapshot(uri.toString(), byteCount, sha256)
        }
    }

    private fun markWalletChanged() {
        reportGeneration++
        reportDataRevision++
        reportDataCache.evictAll()
        reportJob?.cancel(true)
        val currentWallet = wallet ?: return
        val generation = recoveryGeneration.incrementAndGet()
        preparedRecovery = null
        recoveryJob?.cancel(false)
        hasUnsavedChanges = true
        updateSaveIcon()
        val document = runCatching { HomeBankXml.recoverySnapshot(currentWallet) }.getOrElse {
            toast("Recovery copy could not be updated")
            return
        }
        val baseline = savedWalletState
        val snapshot = openedSnapshot
        val uri = fileUri?.toString()
        val added = recoveryTransactionPositions(currentWallet, addedOrdinals)
        val dirty = recoveryTransactionPositions(currentWallet, dirtyOrdinals)
        recoveryJob = recoveryExecutor.submit {
            if (generation != recoveryGeneration.get()) return@submit
            val result = runCatching {
            val fingerprint = HomeBankXml.stateFingerprint(document)
            val changed = fingerprint != baseline
            if (generation != recoveryGeneration.get()) return@submit
            if (!changed) {
                deleteRecoveryFiles()
                return@runCatching false
            }
            val serialized = HomeBankXml.serialize(document)
            if (generation != recoveryGeneration.get()) return@submit
            val target = recoveryFile()
            val temporary = File(filesDir, "$RECOVERY_FILE_NAME.tmp")
            val bytes = serialized.toByteArray(Charsets.UTF_8)
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (generation != recoveryGeneration.get()) return@submit
            android.system.Os.rename(temporary.absolutePath, target.absolutePath)
            check(prefs.edit()
                .putString(PREF_RECOVERY_URI, uri)
                .putLong(PREF_RECOVERY_SOURCE_SIZE, snapshot?.byteCount ?: -1L)
                .putString(PREF_RECOVERY_SOURCE_HASH, snapshot?.sha256)
                .putStringSet(PREF_RECOVERY_ADDED, added)
                .putStringSet(PREF_RECOVERY_DIRTY, dirty)
                .commit())
            if (generation == recoveryGeneration.get()) {
                preparedRecovery = PreparedRecovery(currentWallet, generation, fingerprint, bytes)
            }
            true
            }
            runOnUiThread {
                if (isDestroyed || isFinishing || generation != recoveryGeneration.get() || wallet !== currentWallet) return@runOnUiThread
                result.onFailure { toast("Recovery copy could not be updated") }.onSuccess { changed ->
                    hasUnsavedChanges = changed
                    if (!changed) {
                        pendingAdditions.clear()
                        addedOrdinals.clear()
                        dirtyOrdinals.clear()
                    }
                    updateSaveIcon()
                }
            }
        }
    }

    private fun recoveryFile(): File = File(filesDir, RECOVERY_FILE_NAME)

    private fun recoveryTransactionPositions(wallet: HomeBankWallet, ordinals: Set<Int>): Set<String> {
        if (ordinals.isEmpty()) return emptySet()
        return buildSet {
            wallet.transactions.forEachIndexed { index, txn ->
                if (txn.ordinal in ordinals) add(index.toString())
            }
        }
    }

    private fun clearRecovery() {
        recoveryGeneration.incrementAndGet()
        preparedRecovery = null
        recoveryJob?.cancel(false)
        recoveryExecutor.execute { deleteRecoveryFiles() }
    }

    private fun deleteRecoveryFiles() {
        recoveryFile().delete()
        File(filesDir, "$RECOVERY_FILE_NAME.tmp").delete()
        prefs.edit()
            .remove(PREF_RECOVERY_URI)
            .remove(PREF_RECOVERY_SOURCE_SIZE)
            .remove(PREF_RECOVERY_SOURCE_HASH)
            .remove(PREF_RECOVERY_ADDED)
            .remove(PREF_RECOVERY_DIRTY)
            .commit()
    }

    private fun discardUnsavedChanges(afterDiscarded: () -> Unit) {
        if (walletWriteBlocked()) return
        runCatching {
            val uri = resolveSyncedFile(fileUri ?: return)
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot read file")
            wallet = HomeBankXml.parse(bytes.toString(Charsets.UTF_8))
            savedWalletState = wallet?.let(HomeBankXml::stateFingerprint)
            openedSnapshot = ConflictJournal.snapshot(uri.toString(), bytes)
            canCheckCurrentFileConflicts = true
            hasUnsavedChanges = false
            pendingAdditions.clear()
            addedOrdinals.clear()
            dirtyOrdinals.clear()
            clearRecovery()
            renderAccounts()
            afterDiscarded()
        }.onFailure { toast(it.message ?: "Cannot reload the saved file") }
    }

    private fun reloadCurrentWallet(onFinished: () -> Unit) {
        if (walletWriteBlocked()) {
            onFinished()
            return
        }
        if (hasUnsavedChanges) {
            toast("Save or discard changes before reloading")
            onFinished()
            return
        }
        val uri = fileUri
        if (uri == null) {
            toast("No file open")
            onFinished()
            return
        }
        runCatching {
            val currentUri = resolveSyncedFile(uri)
            val bytes = contentResolver.openInputStream(currentUri)?.use { it.readBytes() } ?: error("Cannot read file")
            val reloadedWallet = HomeBankXml.parse(bytes.toString(Charsets.UTF_8))
            wallet = reloadedWallet
            savedWalletState = HomeBankXml.stateFingerprint(reloadedWallet)
            openedSnapshot = ConflictJournal.snapshot(currentUri.toString(), bytes)
            lastSavedAtMillis = queryLastModified(currentUri)
            canCheckCurrentFileConflicts = true
            pendingAdditions.clear()
            addedOrdinals.clear()
            dirtyOrdinals.clear()
            clearRecovery()
            animateLastSavedOnNextRender = true
            renderAccounts()
            toast("Reloaded")
        }.onFailure { toast(it.message ?: "Cannot reload the file") }
        onFinished()
    }

    private fun saveWallet(afterSaved: (() -> Unit)? = null) {
        if (walletWriteBlocked()) return
        pendingAfterSaveAction = afterSaved
        val requestedUri = fileUri ?: return showSaveRecoveryDialog("No file open", "The original file is unavailable.")
        val uri = runCatching { timedWalletStep("save.resolve") { resolveSyncedFile(requestedUri) } }.getOrElse {
            toast(it.message ?: "Cannot find file in sync folder")
            return
        }
        val wallet = wallet ?: return
        if (!canCheckCurrentFileConflicts && prefs.getString(PREF_BOUND_FILE_URI, null) != uri.toString()) {
            writeWallet(uri, wallet, canReadBackForConflictCheck = false)
            return
        }
        val hasExternalChanges = runCatching { timedWalletStep("save.conflictCheck") {
            val currentBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot read current file")
            val currentSnapshot = ConflictJournal.snapshot(uri.toString(), currentBytes)
            val opened = openedSnapshot
            opened != null && ConflictJournal.hasChanged(opened, currentSnapshot)
        } }.onFailure {
            showConflictDialog(uri, wallet, canReadBackForConflictCheck = false)
        }.getOrNull() ?: return

        if (hasExternalChanges) {
            showConflictDialog(uri, wallet)
        } else {
            writeWallet(uri, wallet)
        }
    }

    private fun showConflictDialog(uri: Uri, wallet: HomeBankWallet, canReadBackForConflictCheck: Boolean = true) {
        val dialog = dialogBuilder()
            .setTitle("The file has been modified since reading it.")
            .setMessage("If you save it, all the external changes could be lost. Save it anyway?")
            .setNegativeButton("Cancel") { _, _ -> pendingAfterSaveAction = null }
            .setPositiveButton("Save Anyway") { _, _ ->
                writeWallet(uri, wallet, canReadBackForConflictCheck)
            }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFFD7192A.toInt())
        }
    }

    private fun showSaveRecoveryDialog(title: String, message: String) {
        val builder = dialogBuilder()
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Save as...") { _, _ -> startSaveAs() }
            .setNegativeButton("Cancel") { _, _ -> pendingAfterSaveAction = null }
        if (pendingAdditions.isNotEmpty()) {
            builder.setNeutralButton("Export QIF") { _, _ -> startPendingQifExport() }
        }
        builder.show()
    }

    private fun handleSaveWriteFailure(error: Throwable, wallet: HomeBankWallet) {
        if (isPermissionDenied(error)) {
            showWriteAccessDialog(wallet)
        } else {
            showSaveRecoveryDialog("Cannot save file", error.message ?: "The original file could not be saved.")
        }
    }

    private fun isPermissionDenied(error: Throwable): Boolean =
        error.message?.contains("Permission Denial", ignoreCase = true) == true ||
            error.cause?.let { isPermissionDenied(it) } == true

    private fun showWriteAccessDialog(wallet: HomeBankWallet) {
        dialogBuilder()
            .setTitle("Write access required")
            .setMessage("Android has not granted write access to this document. Select the same .xhb file again so Homebank Logger can save it.")
            .setPositiveButton("Open file") { _, _ -> requestWriteAccessAndSave(wallet) }
            .setNegativeButton("Cancel") { _, _ -> pendingAfterSaveAction = null }
            .show()
    }

    private fun requestWriteAccessAndSave(wallet: HomeBankWallet) {
        pendingWriteAccessWallet = wallet
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/xml", "text/xml", "application/octet-stream"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                fileUri?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
            }
        }
        startActivityForResult(intent, REQ_WRITE_ACCESS_XHB)
    }

    private fun startPendingQifExport() {
        val wallet = wallet ?: return toast("No file open")
        if (pendingAdditions.isEmpty()) return toast("No pending additions to export")
        pendingQifText = ConflictJournal.exportPendingQif(wallet, pendingAdditions)
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/x-qif"
            putExtra(Intent.EXTRA_TITLE, "homebank-logger-conflicts.qif")
        }, REQ_EXPORT_QIF)
    }

    private fun startSaveAs() {
        if (wallet == null) return toast("No file open")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "homebank-logger.xhb")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }, REQ_SAVE_AS_XHB)
    }

    private fun openedFileLabel(): String {
        val uri = fileUri ?: return ""
        val name = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                }
        }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment
            ?: uri.toString()
        val saved = lastSavedAtMillis?.let { formatDateTime(it) } ?: "unknown"
        return "File: $name  ·  Last saved: $saved"
    }

    private fun queryLastModified(uri: Uri): Long? =
        runCatching {
            contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
                ?.use { cursor ->
                    val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (index >= 0 && cursor.moveToFirst()) cursor.getLong(index).takeIf { it > 0L } else null
                }
        }.getOrNull()

    private fun writeWallet(
        uri: Uri,
        wallet: HomeBankWallet,
        canReadBackForConflictCheck: Boolean = true,
        onFailure: (Throwable) -> Unit = { handleSaveWriteFailure(it, wallet) },
    ) {
        if (walletWriteBlocked() || !wallet.hasDocument) return
        val prepared = preparedRecovery?.takeIf {
            it.wallet === wallet && it.generation == recoveryGeneration.get()
        }
        val document = runCatching {
            if (prepared == null) timedWalletStep("save.snapshot") { HomeBankXml.recoverySnapshot(wallet) } else null
        }.getOrElse {
            onFailure(it)
            return
        }
        savingWallet = true
        val previewAccounts = wallet.accounts.toList()
        saveDotVisible = true
        updateSaveIcon()
        saveBlinkHandler.postDelayed(saveBlink, 350)
        walletSaveExecutor.execute {
            val result = runCatching {
                if (prepared != null) android.util.Log.d("WalletTiming", "save.reusedRecovery")
                val fingerprint = prepared?.fingerprint
                    ?: timedWalletStep("save.fingerprint") { HomeBankXml.stateFingerprint(checkNotNull(document)) }
                val bytes = prepared?.bytes
                    ?: timedWalletStep("save.serialize") { HomeBankXml.serialize(checkNotNull(document)).toByteArray(Charsets.UTF_8) }
                val snapshot = ConflictJournal.snapshot(uri.toString(), bytes)
                timedWalletStep("save.write") {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("Cannot write file")
                }
                timedWalletStep("save.previewCache") { writeWalletPreview(snapshot, wallet, previewAccounts) }
                snapshot to fingerprint
            }
            runOnUiThread {
                savingWallet = false
                saveBlinkHandler.removeCallbacks(saveBlink)
                if (isDestroyed || isFinishing) return@runOnUiThread
                result.onSuccess { (snapshot, fingerprint) ->
                    finishWalletSave(uri, snapshot, fingerprint, canReadBackForConflictCheck)
                }.onFailure {
                    updateSaveIcon()
                    onFailure(it)
                }
            }
        }
    }

    private fun finishWalletSave(uri: Uri, snapshot: FileSnapshot, fingerprint: String, canReadBackForConflictCheck: Boolean) {
        openedSnapshot = snapshot
        fileUri = uri
        bindFileToSyncFolder(uri)
        lastSavedAtMillis = System.currentTimeMillis()
        canCheckCurrentFileConflicts = canReadBackForConflictCheck
        pendingAdditions.clear()
        addedOrdinals.clear()
        dirtyOrdinals.clear()
        hasUnsavedChanges = false
        savedWalletState = fingerprint
        updateSaveIcon()
        clearRecovery()
        prefs.edit().putString(PREF_LAST_URI, uri.toString()).apply()
        toast("Saved")
        when (screen) {
            Screen.ACCOUNTS -> headerSubtitleView?.text = openedFileLabel()
            Screen.TRANSACTIONS -> refreshVisibleTransactionList?.invoke()
            else -> Unit
        }
        val afterSaved = pendingAfterSaveAction
        pendingAfterSaveAction = null
        afterSaved?.invoke()
    }

    private fun showAccountDetail(accountKey: Int) {
        val wallet = wallet ?: return
        val account = wallet.account(accountKey) ?: return
        val currencyKey = account.currencyKey
        dialogBuilder()
            .setTitle(account.name)
            .setMessage(
                "Institution: ${account.bankName.ifBlank { "(none)" }}\n" +
                    "Reconciled: ${formatMoney(account.balances.reconciled, wallet, currencyKey)}\n" +
                    "Cleared: ${formatMoney(account.balances.cleared, wallet, currencyKey)}\n" +
                    "Today: ${formatMoney(account.balances.today, wallet, currencyKey)}\n" +
                    "Future: ${formatMoney(account.balances.future, wallet, currencyKey)}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun visibleSummaryAccounts(wallet: HomeBankWallet): List<Account> =
        wallet.accounts
            .filter { showInactiveAccounts || (!it.isClosed && !it.isHiddenFromSummary) }
            .sortedWith(compareBy({ groupSortKey(wallet, it) }, { it.position }, { it.name }))

    private fun groupedAccounts(wallet: HomeBankWallet, accounts: List<Account>): List<AccountGroupView> =
        accounts.groupBy { groupTitle(wallet, it) }
            .map { (title, list) -> AccountGroupView(title, list.sortedWith(compareBy({ it.position }, { it.name }))) }
            .sortedBy { it.title.lowercase(Locale.ROOT) }

    private fun groupTitle(wallet: HomeBankWallet, account: Account): String =
        when (accountGroupBy) {
            GroupBy.TYPE -> accountTypeName(account.type)
            GroupBy.GROUP -> wallet.groups.firstOrNull { it.key == account.groupKey }?.name ?: "Ungrouped"
            GroupBy.INSTITUTION -> account.bankName.ifBlank { "(no institution)" }
        }

    private fun groupSortKey(wallet: HomeBankWallet, account: Account): String =
        when (accountGroupBy) {
            GroupBy.GROUP -> "%06d".format(account.groupKey)
            else -> groupTitle(wallet, account).lowercase(Locale.ROOT)
        }

    private fun accountTypeName(type: Int): String = when (type) {
        1 -> "Bank"
        2 -> "Cash"
        3 -> "Asset"
        4 -> "Credit card"
        5 -> "Liability"
        6 -> "Checking"
        7 -> "Savings"
        else -> "None"
    }

    private fun runningBalances(wallet: HomeBankWallet, accountKey: Int): Map<Int, Double> {
        val account = wallet.account(accountKey) ?: return emptyMap()
        var running = account.initial
        val result = mutableMapOf<Int, Double>()
        wallet.transactions
            .filter { it.accountKey == accountKey }
            .filter { it.status != HomeBankFlags.TXN_STATUS_VOID }
            .sortedWith(compareBy<Transaction> { it.dateJulian }.thenBy { it.ordinal })
            .forEach {
                running += it.amount
                result[it.ordinal] = running
            }
        return result
    }

    private fun matchesText(txn: Transaction, needle: String?, lookups: TransactionLookups): Boolean {
        if (needle == null) return true
        val splitText = txn.splits.joinToString(" ") { split ->
            "${lookups.categoryNames[split.categoryKey].orEmpty()} ${split.memo}"
        }
        return listOf(
            txn.memo,
            txn.number,
            txn.tags,
            lookups.payeeNames[txn.payeeKey].orEmpty(),
            lookups.categoryNames[txn.categoryKey].orEmpty(),
            lookups.accountNames[txn.accountKey].orEmpty(),
            splitText,
        ).any { it.lowercase(Locale.ROOT).contains(needle) }
    }

    private fun parseFilterDate(text: String): Int? =
        text.takeIf { it.isNotBlank() }
            ?.let { runCatching { HomeBankDate.toJulianDay(parseDate(it)) }.getOrNull() }

    private fun matchesDate(txn: Transaction, from: Int?, to: Int?): Boolean =
        (from == null || txn.dateJulian >= from) && (to == null || txn.dateJulian <= to)

    private fun matchesDate(txn: Transaction, fromText: String, toText: String): Boolean {
        return matchesDate(txn, parseFilterDate(fromText), parseFilterDate(toText))
    }

    private fun transferTitle(lookups: TransactionLookups, txn: Transaction): String =
        if (txn.amount < 0) "> ${lookups.accountNames[txn.destinationAccountKey].orEmpty()}"
        else "< ${lookups.accountNames[txn.destinationAccountKey].orEmpty()}"

    private fun findPayeeKey(wallet: HomeBankWallet, name: String): Int =
        wallet.payees.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }?.key ?: 0

    private fun memoSuggestions(wallet: HomeBankWallet): List<String> {
        if (!prefAutocompleteHistory()) return emptyList()
        val cutoff = historyCutoffJulian()
        return wallet.transactions
            .asSequence()
            .filter { cutoff == null || it.dateJulian >= cutoff }
            .sortedWith(compareByDescending<Transaction> { it.dateJulian }.thenByDescending { it.ordinal })
            .flatMap { transaction ->
                sequence {
                    yield(transaction.memo)
                    transaction.splits.forEach { yield(it.memo) }
                }
            }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    private fun tagSuggestions(wallet: HomeBankWallet): List<String> {
        if (!prefAutocompleteHistory()) return emptyList()
        val cutoff = historyCutoffJulian()
        return wallet.transactions
            .asSequence()
            .filter { cutoff == null || it.dateJulian >= cutoff }
            .flatMap { it.tags.splitTags().asSequence() }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    private fun mergeTagText(vararg rawValues: String): String {
        val merged = mutableListOf<String>()
        rawValues.asSequence()
            .flatMap { it.splitTags().asSequence() }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { tag ->
                if (merged.none { it.equals(tag, ignoreCase = true) }) merged += tag
            }
        return merged.joinToString("; ")
    }

    private fun mergeMemoText(mainMemo: String, splitMemo: String): String {
        val main = mainMemo.trim()
        val split = splitMemo.trim()
        return when {
            main.isEmpty() -> split
            split.isEmpty() -> main
            main == split -> main
            else -> "$main; $split"
        }
    }

    private fun String.splitTags(): List<String> =
        trim().split(Regex("[,;\\s]+")).filter { it.isNotBlank() }

    private fun historyCutoffJulian(): Int? {
        val days = prefHistoryDays()
        if (days <= 0) return null
        return HomeBankDate.toJulianDay(LocalDate.now().minusDays(days.toLong()))
    }

    private fun accountItems(wallet: HomeBankWallet, selectedKey: Int): List<Pair<Int, String>> =
        wallet.accounts
            .filter { !prefHideClosedAccountChoices() || !it.isClosed || it.key == selectedKey }
            .sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }))
            .map { it.key to if (it.isClosed) "${it.name} (closed)" else it.name }

    private fun allPaymentOptions(): List<Pair<Int, String>> = listOf(
        HomeBankFlags.PAYMODE_NONE to "(none)",
        HomeBankFlags.PAYMODE_CCARD to "Credit card",
        HomeBankFlags.PAYMODE_CHECK to "Check",
        HomeBankFlags.PAYMODE_CASH to "Cash",
        HomeBankFlags.PAYMODE_XFER to "Bank transfer",
        HomeBankFlags.PAYMODE_DCARD to "Debit card",
        HomeBankFlags.PAYMODE_REPEATPMT to "Standing order",
        HomeBankFlags.PAYMODE_EPAYMENT to "Electronic payment",
        HomeBankFlags.PAYMODE_DEPOSIT to "Deposit",
        HomeBankFlags.PAYMODE_FEE to "FI fee",
        HomeBankFlags.PAYMODE_DIRECTDEBIT to "Direct debit",
        HomeBankFlags.PAYMODE_MOBPHONE to "Mobile phone",
    )

    private fun configurablePaymentOptions(): List<Pair<Int, String>> =
        allPaymentOptions().filter { it.first != HomeBankFlags.PAYMODE_NONE }

    private fun paymentOptions(selected: Int?): List<Pair<Int, String>> {
        val hidden = hiddenPaymentModes()
        return allPaymentOptions().filter {
            it.first == HomeBankFlags.PAYMODE_NONE || it.first == selected || !hidden.contains(it.first.toString())
        }
    }

    private fun paymentIcon(payMode: Int): Int = when (payMode) {
        HomeBankFlags.PAYMODE_CCARD -> R.drawable.ic_payment_credit_card
        HomeBankFlags.PAYMODE_CHECK -> R.drawable.ic_payment_check
        HomeBankFlags.PAYMODE_CASH -> R.drawable.ic_payment_cash
        HomeBankFlags.PAYMODE_XFER -> R.drawable.ic_payment_bank_transfer
        HomeBankFlags.PAYMODE_DCARD -> R.drawable.ic_payment_debit_card
        HomeBankFlags.PAYMODE_REPEATPMT -> R.drawable.ic_payment_standing_order
        HomeBankFlags.PAYMODE_EPAYMENT -> R.drawable.ic_payment_electronic
        HomeBankFlags.PAYMODE_DEPOSIT -> R.drawable.ic_payment_deposit
        HomeBankFlags.PAYMODE_FEE -> R.drawable.ic_payment_fee
        HomeBankFlags.PAYMODE_DIRECTDEBIT -> R.drawable.ic_payment_direct_debit
        HomeBankFlags.PAYMODE_MOBPHONE -> R.drawable.ic_payment_mobile
        else -> R.drawable.ic_payment_none
    }

    private fun statusIcon(status: Int): Int? = when (status) {
        HomeBankFlags.TXN_STATUS_CLEARED -> R.drawable.ic_status_clear_homebank
        HomeBankFlags.TXN_STATUS_RECONCILED -> R.drawable.ic_status_recon_homebank
        HomeBankFlags.TXN_STATUS_VOID -> R.drawable.ic_status_void_homebank
        else -> null
    }

    private fun hiddenPaymentModes(): Set<String> =
        prefs.getStringSet(PREF_HIDDEN_PAYMENT_MODES, emptySet())?.toSet().orEmpty()

    private fun shownModesLabel(shown: Set<String>): String {
        if (shown.isEmpty()) return "No payment modes shown"
        val names = configurablePaymentOptions().filter { shown.contains(it.first.toString()) }.joinToString { it.second }
        return "Shown: $names"
    }

    private fun showPaymentModesDialog(modes: List<Pair<Int, String>>, shown: MutableSet<String>, onChanged: () -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        modes.forEach { (key, label) ->
            box.addView(CheckBox(this).apply {
                text = label
                isChecked = shown.contains(key.toString())
                textSize = 16f
                setPadding(0, dp(8), 0, dp(8))
                setCompoundDrawablesWithIntrinsicBounds(paymentIcon(key), 0, 0, 0)
                compoundDrawablePadding = dp(14)
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) shown += key.toString() else shown -= key.toString()
                    onChanged()
                }
            }, matchWrap())
        }
        dialogBuilder()
            .setTitle("Show payment modes")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .show()
    }

    private fun visibleTransactionColumns(accountView: Boolean): List<TxnColumn> {
        val saved = prefs.getStringSet(PREF_TXN_COLUMNS, null)
        val selected = saved?.mapNotNull { name -> runCatching { TxnColumn.valueOf(name) }.getOrNull() }?.toSet()
            ?: TxnColumn.entries.filter { it.defaultVisible }.toSet()
        return listOf(TxnColumn.FLAG) + TxnColumn.entries.filter { column ->
            column != TxnColumn.FLAG
        }.filter { column ->
            column != TxnColumn.BALANCE || accountView
        }.filter { it in selected }
    }

    private fun showTransactionColumnsDialog() {
        val accountView = currentAccountFilter != null
        val columns = TxnColumn.entries.filter { column ->
            column != TxnColumn.FLAG && (column != TxnColumn.BALANCE || accountView)
        }
        val selected = visibleTransactionColumns(accountView).map { it.name }.toMutableSet()
        val labels = columns.map { it.dialogLabel }.toTypedArray()
        val checked = columns.map { selected.contains(it.name) }.toBooleanArray()
        dialogBuilder()
            .setTitle("Columns")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val key = columns[which].name
                if (isChecked) selected += key else selected -= key
            }
            .setPositiveButton("Apply") { _, _ ->
                prefs.edit().putStringSet(PREF_TXN_COLUMNS, selected).apply()
                renderTransactions(currentAccountFilter)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun transactionComparator(lookups: TransactionLookups, balances: Map<Int, Double>): Comparator<Transaction> {
        val comparator = when (txnSortColumn) {
            TxnSort.FLAG -> compareBy<Transaction> { it.status }.thenBy { it.payMode }
            TxnSort.DATE -> compareBy<Transaction> { it.dateJulian }.thenBy { it.ordinal }
            TxnSort.PAY_NUMBER -> compareBy<Transaction> { it.number.lowercase(Locale.ROOT) }
            TxnSort.PAYEE -> compareBy<Transaction> { (lookups.payeeNames[it.payeeKey] ?: transferTitle(lookups, it)).lowercase(Locale.ROOT) }
            TxnSort.CATEGORY -> compareBy<Transaction> { lookups.categoryNames[it.categoryKey].orEmpty().lowercase(Locale.ROOT) }
            TxnSort.TAGS -> compareBy<Transaction> { it.tags.lowercase(Locale.ROOT) }
            TxnSort.STATUS -> compareBy<Transaction> { it.status }
            TxnSort.ACCOUNT -> compareBy<Transaction> { lookups.accountNames[it.accountKey].orEmpty().lowercase(Locale.ROOT) }
            TxnSort.EXPENSE -> compareBy<Transaction> { if (it.amount < 0) abs(it.amount) else 0.0 }
            TxnSort.INCOME -> compareBy<Transaction> { if (it.amount > 0) it.amount else 0.0 }
            TxnSort.BALANCE -> compareBy<Transaction> { balances[it.ordinal] ?: 0.0 }
            TxnSort.MEMO -> compareBy<Transaction> { it.memo.lowercase(Locale.ROOT) }
        }
        return if (txnSortAscending) comparator.thenBy { it.ordinal } else comparator.reversed().thenByDescending { it.ordinal }
    }

    private fun moveTransactionPreservingMetadata(wallet: HomeBankWallet, txn: Transaction, direction: Int) {
        if (walletWriteBlocked()) return
        val previousElements = wallet.transactions.associate { it.ordinal to it.sourceElement }
        val trackedSets = listOf(addedOrdinals, dirtyOrdinals, selectedTxnOrdinals, expandedReportTransactions)
        val trackedElements = trackedSets.map { ordinals -> ordinals.mapNotNull { previousElements[it] }.toSet() }
        runCatching {
            val moved = HomeBankXml.moveTransactionInAccount(wallet, txn, direction) ?: return
            val newOrdinals = wallet.transactions.associate { it.sourceElement to it.ordinal }
            trackedSets.zip(trackedElements).forEach { (ordinals, elements) ->
                ordinals.clear()
                ordinals.addAll(elements.mapNotNull { newOrdinals[it] })
            }
            if (moved.ordinal !in addedOrdinals) dirtyOrdinals += moved.ordinal
            pendingAdditions.clear()
            wallet.transactions.filter { it.ordinal in addedOrdinals }
                .forEach { pendingAdditions += ConflictJournal.createPending(it) }
            wallet.withRecomputedBalances()
            markWalletChanged()
            refreshVisibleTransactionList?.invoke() ?: renderTransactions(currentAccountFilter)
        }.onFailure { toast(it.message ?: "Unable to move transaction") }
    }

    private fun showTransactionActionDialog(txn: Transaction) {
        val wallet = wallet ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        lateinit var dialog: AlertDialog

        fun addAction(icon: Int, label: String, enabled: Boolean = true, action: () -> Unit) {
            box.addView(iconTextButton(icon, label) {
                dialog.dismiss()
                action()
            }.apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.35f
            }, matchWrap())
        }

        val sameDay = wallet.transactions
            .filter { it.accountKey == txn.accountKey && it.dateJulian == txn.dateJulian }
            .sortedByDescending { it.ordinal }
        val dayIndex = sameDay.indexOfFirst { it.ordinal == txn.ordinal }
        val canMoveUp = currentAccountFilter != null && dayIndex > 0
        val canMoveDown = currentAccountFilter != null && dayIndex >= 0 && dayIndex < sameDay.lastIndex
        addAction(R.drawable.ic_select_homebank, "Select transaction") {
            selectedTxnOrdinals += txn.ordinal
            refreshVisibleTransactionList?.invoke() ?: renderTransactions(currentAccountFilter)
        }
        if (canMoveUp) {
                addAction(R.drawable.ic_hb_go_up, "Move up") {
                moveTransactionPreservingMetadata(wallet, txn, -1)
            }
        }
        if (canMoveDown) {
                addAction(R.drawable.ic_hb_go_down, "Move down") {
                moveTransactionPreservingMetadata(wallet, txn, 1)
            }
        }
        addAction(R.drawable.ic_hb_ope_herit, "Inherit transaction") {
            showTransactionEditor(txn, currentAccountFilter, inherit = true)
        }
        addAction(R.drawable.ic_hb_ope_edit, "Edit transaction") {
            showTransactionEditor(txn, currentAccountFilter)
        }
        addAction(R.drawable.ic_hb_ope_delete, "Delete transaction") {
            if (walletWriteBlocked()) return@addAction
            replaceExistingIfNeeded(txn)
            wallet.withRecomputedBalances()
            markWalletChanged()
            refreshVisibleTransactionList?.invoke() ?: renderTransactions(currentAccountFilter)
        }

        dialog = dialogBuilder()
            .setTitle("Transaction")
            .setView(box)
            .setNegativeButton("Close", null)
            .show()
    }

    private fun statusLabel(status: Int): String = when (status) {
        HomeBankFlags.TXN_STATUS_CLEARED -> "Cleared"
        HomeBankFlags.TXN_STATUS_RECONCILED -> "Reconciled"
        HomeBankFlags.TXN_STATUS_VOID -> "Void"
        else -> ""
    }

    private fun prefHideClosedAccountChoices(): Boolean = true

    private fun prefAutocompleteHistory(): Boolean =
        prefs.getBoolean(PREF_AUTOCOMPLETE, true)

    private fun prefAppLock(): Boolean =
        prefs.getBoolean(PREF_APP_LOCK, false)

    private fun prefUnlockValidityMinutes(): Int =
        prefs.getInt(PREF_UNLOCK_VALIDITY_MINUTES, 5).coerceAtLeast(1)

    private fun authenticationExpired(): Boolean =
        backgroundedAtElapsed > 0L &&
            SystemClock.elapsedRealtime() - backgroundedAtElapsed >= prefUnlockValidityMinutes() * 60_000L

    private fun prefHistoryDays(): Int =
        prefs.getInt(PREF_HISTORY_DAYS, prefs.getInt(PREF_HISTORY_MONTHS, 12) * 30)

    private fun themeToggleIcon(): Int =
        if (nightMode) R.drawable.ic_sun_homebank else R.drawable.ic_moon_homebank

    private fun themeToggleLabel(): String =
        if (nightMode) "Day mode" else "Night mode"

    private fun toggleNightMode() {
        followSystemTheme = false
        nightMode = !nightMode
        prefs.edit()
            .putBoolean(PREF_FOLLOW_SYSTEM_THEME, false)
            .putBoolean(PREF_NIGHT_MODE, nightMode)
            .apply()
        applySystemColors()
        when (screen) {
            Screen.ACCOUNTS -> renderAccounts()
            Screen.TRANSACTIONS -> renderTransactions(currentAccountFilter)
            Screen.REPORT -> renderStatistics()
            Screen.OPEN -> if (wallet == null) renderOpenScreen() else renderAccounts()
        }
    }

    private fun applySystemColors() {
        window.statusBarColor = COLOR_SURFACE
        window.navigationBarColor = COLOR_PAGE
        window.decorView.systemUiVisibility = if (nightMode) {
            0
        } else {
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        if (::root.isInitialized) root.setBackgroundColor(COLOR_PAGE)
    }

    private fun applyEdgeToEdgeInsets() {
        if (Build.VERSION.SDK_INT < 35) return
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun deviceNightMode(): Boolean =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private val COLOR_PAGE: Int get() = if (nightMode) 0xFF252827.toInt() else 0xFFF7F7F2.toInt()
    private val COLOR_SURFACE: Int get() = if (nightMode) 0xFF303332.toInt() else Color.WHITE
    private val COLOR_HEADER: Int get() = if (nightMode) 0xFF383C3A.toInt() else 0xFFEDEDE7.toInt()
    private val COLOR_DROPDOWN: Int get() = if (nightMode) 0xFF3B403E.toInt() else Color.WHITE
    private val COLOR_TOTAL: Int get() = if (nightMode) 0xFF343B37.toInt() else 0xFFF0F5EC.toInt()
    private val COLOR_GRAND_TOTAL: Int get() = if (nightMode) 0xFF3B4740.toInt() else 0xFFE2ECDE.toInt()
    private val COLOR_SELECTED: Int get() = if (nightMode) 0xFF4B514E.toInt() else 0xFFE2E0D8.toInt()
    private val COLOR_FUTURE: Int get() = if (nightMode) 0xFF344149.toInt() else 0xFFE7F1F6.toInt()
    private val COLOR_TEXT: Int get() = if (nightMode) 0xFFF0F3F1.toInt() else 0xFF1F2A24.toInt()
    private val COLOR_MUTED: Int get() = if (nightMode) 0xFFB2BCB7.toInt() else 0xFF66746C.toInt()
    private val COLOR_INCOME: Int get() = if (nightMode) 0xFF67C98D.toInt() else 0xFF2E8B57.toInt()
    private val COLOR_EXPENSE: Int get() = if (nightMode) 0xFFFF9461.toInt() else 0xFFE66A2C.toInt()

    private fun saveIcon(): Int = when {
        savingWallet && !saveDotVisible -> R.drawable.ic_file_save_no_dot_homebank
        savingWallet || hasUnsavedChanges -> R.drawable.ic_file_save_dirty_homebank
        else -> R.drawable.ic_file_save_homebank
    }

    private fun updateSaveIcon() {
        saveToolbarButton?.setImageResource(saveIcon())
    }

    private fun addHeader(title: String, subtitle: String) {
        headerSubtitleView = null
        root.addView(TextView(this).apply {
            text = title
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(COLOR_TEXT)
            setPadding(dp(14), dp(10), dp(14), dp(2))
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) {
            val subtitleView = TextView(this).apply {
                textSize = 13f
                setTextColor(COLOR_MUTED)
                setPadding(dp(14), 0, dp(14), dp(8))
            }
            root.addView(subtitleView)
            headerSubtitleView = subtitleView
            if (animateLastSavedOnNextRender && subtitle.contains("Last saved:")) {
                animateLastSavedOnNextRender = false
                typeLastSaved(subtitleView, subtitle)
            } else {
                subtitleView.text = subtitle
            }
        }
    }

    private fun typeLastSaved(view: TextView, text: String) {
        val marker = "Last saved:"
        val markerIndex = text.indexOf(marker)
        if (markerIndex < 0) {
            view.text = text
            return
        }
        val fixedText = text.substring(0, markerIndex)
        val animatedText = text.substring(markerIndex)
        view.text = fixedText
        animatedText.indices.forEach { index ->
            view.postDelayed({
                if (view.isAttachedToWindow) {
                    view.text = fixedText + animatedText.substring(0, index + 1)
                }
            }, index * 24L)
        }
    }

    private fun addIconToolbar(vararg actions: ToolAction) {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), 0, dp(8), dp(8))
            actions.forEach { action ->
                val button = iconButton(action.icon, action.label, action.action)
                if (action.label == "Save") saveToolbarButton = button
                addView(button)
            }
        }
        scroll.addView(bar)
        root.addView(scroll)
    }

    private fun addStatisticsToolbar(wallet: HomeBankWallet, vararg actions: ToolAction) {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(8))
            actions.forEach { action -> addView(iconButton(action.icon, action.label, action.action)) }

            val available = listOf(null) + wallet.filters.sortedBy { it.name.lowercase(Locale.ROOT) }
            val labels = available.map { it?.name ?: "All transactions" }
            val adapter = ThemedStringAdapter(
                this@MainActivity,
                labels,
                COLOR_TEXT,
                COLOR_DROPDOWN,
                collapsedBackgroundColor = COLOR_PAGE,
            )
            val spinner = Spinner(this@MainActivity).apply {
                contentDescription = "Custom HomeBank filter"
                this.adapter = adapter
                setPopupBackgroundDrawable(android.graphics.drawable.ColorDrawable(COLOR_DROPDOWN))
                val selectedKey = prefs.getInt(PREF_REPORT_FILTER, 0)
                val selectedIndex = available.indexOfFirst { it?.key == selectedKey }.coerceAtLeast(0)
                setSelection(selectedIndex, false)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                        (view as? TextView)?.apply {
                            setTextColor(COLOR_TEXT)
                            textSize = 14f
                        }
                        val newKey = available.getOrNull(position)?.key ?: 0
                        if (prefs.getInt(PREF_REPORT_FILTER, 0) != newKey) {
                            prefs.edit().putInt(PREF_REPORT_FILTER, newKey).apply()
                            renderStatistics()
                        }
                    }

                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                }
            }
            addView(spinner, LinearLayout.LayoutParams(dp(190), dp(44)))
        }
        scroll.addView(bar)
        root.addView(scroll)
    }

    private fun accountHeaderRow(): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(COLOR_HEADER)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            if (showAccountDetails) {
                addView(tableHeaderButton("Accounts", 220, resizeKey = "accounts:NAME") {})
                addView(tableHeaderButton("Reconciled", 116, Gravity.END, "accounts:RECONCILED") {})
                addView(tableHeaderButton("Cleared", 116, Gravity.END, "accounts:CLEARED") {})
                addView(tableHeaderButton("Today", 116, Gravity.END, "accounts:TODAY") {})
                addView(tableHeaderButton("Future", 116, Gravity.END, "accounts:FUTURE") {})
            } else {
                addView(tableHeaderButton("Accounts", accountNameDefaultWidth(), resizeKey = "accounts:NAME") {})
                addView(tableHeaderButton("Today", 132, Gravity.END, "accounts:TODAY") {})
            }
        }

    private fun accountNameDefaultWidth(): Int = if (showAccountDetails) 220 else {
        val screenWidth = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
        (screenWidth - 164).coerceAtLeast(120)
    }

    private fun groupHeader(title: String, accounts: List<Account>): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(4))
            setOnClickListener {
                accountScrollY = currentAccountScrollY()
                if (collapsedGroups.contains(title)) collapsedGroups.remove(title) else collapsedGroups.add(title)
                renderAccounts()
            }
            addView(TextView(context).apply {
                text = if (collapsedGroups.contains(title)) "> $title" else "v $title"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = "${accounts.size}"
                textSize = 12f
                setTextColor(COLOR_MUTED)
                gravity = Gravity.END
            }, LinearLayout.LayoutParams(dp(60), -2))
        }

    private fun currentAccountScrollY(): Int {
        fun findScroll(view: View): ScrollView? {
            if (view is ScrollView) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    findScroll(view.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
        return findScroll(root)?.scrollY ?: accountScrollY
    }

    private fun accountRow(wallet: HomeBankWallet, account: Account): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_SURFACE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(registerResizableColumn(TextView(context).apply {
                text = if (account.isClosed) "${account.name} (closed)" else account.name
                textSize = 15f
                setTextColor(if (account.isClosed) COLOR_MUTED else COLOR_TEXT)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }, "accounts:NAME", accountNameDefaultWidth()))
            if (showAccountDetails) {
                addView(registerResizableColumn(accountAmountText(wallet, account, account.balances.reconciled), "accounts:RECONCILED", 116))
                addView(registerResizableColumn(accountAmountText(wallet, account, account.balances.cleared), "accounts:CLEARED", 116))
                addView(registerResizableColumn(accountAmountText(wallet, account, account.balances.today, large = true), "accounts:TODAY", 116))
                addView(registerResizableColumn(accountAmountText(wallet, account, account.balances.future), "accounts:FUTURE", 116))
            } else {
                addView(registerResizableColumn(accountAmountText(wallet, account, account.balances.today, large = true, width = 132), "accounts:TODAY", 132))
            }
            setOnClickListener { renderTransactions(account.key) }
            setOnLongClickListener {
                showAccountDetail(account.key)
                true
            }
        }

    private fun accountTotalRow(wallet: HomeBankWallet, title: String, accounts: List<Account>): View {
        val base = wallet.baseCurrencyKey
        val total = accounts.sumInBase(wallet) { it.balances.today }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(COLOR_TOTAL)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(registerResizableColumn(TextView(context).apply {
                text = "Total $title"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
            }, "accounts:NAME", accountNameDefaultWidth()))
            if (showAccountDetails) {
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.reconciled }), "accounts:RECONCILED", 116))
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.cleared }), "accounts:CLEARED", 116))
                addView(registerResizableColumn(totalAmountText(wallet, base, total), "accounts:TODAY", 116))
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.future }), "accounts:FUTURE", 116))
            } else {
                addView(registerResizableColumn(totalAmountText(wallet, base, total, width = 132), "accounts:TODAY", 132))
            }
        }
    }

    private fun accountGrandTotalRow(wallet: HomeBankWallet, accounts: List<Account>): View {
        val base = wallet.baseCurrencyKey
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(COLOR_GRAND_TOTAL)
            setPadding(dp(8), dp(9), dp(8), dp(9))
            addView(registerResizableColumn(TextView(context).apply {
                text = "Grand total"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(COLOR_TEXT)
            }, "accounts:NAME", accountNameDefaultWidth()))
            if (showAccountDetails) {
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.reconciled }), "accounts:RECONCILED", 116))
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.cleared }), "accounts:CLEARED", 116))
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.today }), "accounts:TODAY", 116))
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.future }), "accounts:FUTURE", 116))
            } else {
                addView(registerResizableColumn(totalAmountText(wallet, base, accounts.sumInBase(wallet) { it.balances.today }, width = 132), "accounts:TODAY", 132))
            }
        }
    }

    private fun accountAmountText(wallet: HomeBankWallet, account: Account, value: Double, large: Boolean = false, width: Int = 116): View =
        TextView(this).apply {
            text = formatMoney(value, wallet, account.currencyKey)
            textSize = if (large) 17f else 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.END
            setTextColor(amountColor(value))
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun totalAmountText(wallet: HomeBankWallet, currencyKey: Int, value: Double, width: Int = 116): View =
        TextView(this).apply {
            text = formatMoney(value, wallet, currencyKey)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.END
            setTextColor(amountColor(value))
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun List<Account>.sumInBase(wallet: HomeBankWallet, selector: (Account) -> Double): Double =
        sumOf { account -> wallet.amountInBase(selector(account), account.currencyKey) }

    private fun transactionHeaderRow(columns: List<TxnColumn>, onSort: (TxnSort) -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(COLOR_HEADER)
            setPadding(dp(4), dp(5), dp(4), dp(5))
            columns.forEach { column ->
                if (column == TxnColumn.FLAG) {
                    addView(tableIconHeader(R.drawable.ic_settings_homebank, "Columns") { showTransactionColumnsDialog() })
                } else {
                    val marker = if (txnSortColumn == column.sort) if (txnSortAscending) " ^" else " v" else ""
                    addView(tableHeaderButton(column.label + marker, column.width, column.gravity, "txn:${column.name}") { onSort(column.sort) })
                }
            }
        }

    private fun bindTransactionRow(
        row: LinearLayout,
        wallet: HomeBankWallet,
        lookups: TransactionLookups,
        txn: Transaction,
        showBalance: Boolean,
        balance: Double?,
        columns: List<TxnColumn>,
        selected: Boolean,
        onSelectionChanged: () -> Unit,
    ) {
        row.apply {
            removeAllViews()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val isFuture = txn.localDate.isAfter(LocalDate.now())
            setBackgroundColor(
                when {
                    selected -> COLOR_SELECTED
                    isFuture -> COLOR_FUTURE
                    else -> COLOR_SURFACE
                },
            )
            setPadding(dp(4), dp(5), dp(4), dp(5))
            val payee = lookups.payeeNames[txn.payeeKey]
                ?: if (txn.isTransfer) transferTitle(lookups, txn) else ""
            val category = if (txn.splits.isNotEmpty()) "- split -" else lookups.categoryNames[txn.categoryKey].orEmpty()
            columns.forEach { column ->
                val width = columnWidth("txn:${column.name}", column.width)
                when (column) {
                    TxnColumn.FLAG -> addView(statusCell(txn))
                    TxnColumn.DATE -> addView(tableText(formatDate(txn.localDate), width, COLOR_TEXT))
                    TxnColumn.PAY_NUMBER -> addView(payNumberCell(txn, width))
                    TxnColumn.PAYEE -> addView(tableText(payee.ifBlank { lookups.accountNames[txn.accountKey].orEmpty() }, width, COLOR_TEXT))
                    TxnColumn.CATEGORY -> addView(tableText(category, width, COLOR_MUTED))
                    TxnColumn.TAGS -> addView(tableText(txn.tags, width, COLOR_MUTED))
                    TxnColumn.STATUS -> addView(statusIconCell(txn, width))
                    TxnColumn.ACCOUNT -> addView(tableText(lookups.accountNames[txn.accountKey].orEmpty(), width, COLOR_MUTED))
                    TxnColumn.EXPENSE -> addView(amountCell(if (txn.amount < 0) txn.amount else null, wallet, txn, width))
                    TxnColumn.INCOME -> addView(amountCell(if (txn.amount > 0) txn.amount else null, wallet, txn, width))
                    TxnColumn.BALANCE -> if (showBalance) addView(balanceCell(balance, wallet, txn, width))
                    TxnColumn.MEMO -> addView(tableText(txn.memo, width, COLOR_MUTED))
                }
                if (column != TxnColumn.FLAG && (column != TxnColumn.BALANCE || showBalance)) {
                    registerResizableColumn(getChildAt(childCount - 1), "txn:${column.name}", column.width)
                }
            }
            setOnClickListener {
                if (selectedTxnOrdinals.isNotEmpty()) onSelectionChanged()
                else showTransactionEditor(txn, currentAccountFilter)
            }
            setOnLongClickListener {
                if (selectedTxnOrdinals.isNotEmpty()) onSelectionChanged()
                else showTransactionActionDialog(txn)
                true
            }
        }
    }

    private fun transactionStatistics(
        wallet: HomeBankWallet,
        lookups: TransactionLookups,
        filteredTransactions: List<Transaction>,
        accountKey: Int?,
    ): String {
        val selectedTransactions = filteredTransactions.filter { it.ordinal in selectedTxnOrdinals }
        val measuredTransactions =
            if (selectedTxnOrdinals.isEmpty()) filteredTransactions else selectedTransactions
        val amounts = measuredTransactions.map { txn ->
            if (accountKey != null) {
                txn.amount
            } else {
                val currencyKey = lookups.accountCurrencies[txn.accountKey] ?: wallet.baseCurrencyKey
                wallet.amountInBase(txn.amount, currencyKey)
            }
        }
        val sum = amounts.sum()
        val average = if (amounts.isEmpty()) 0.0 else sum / amounts.size
        val income = amounts.filter { it > 0.0 }.sum()
        val expense = -amounts.filter { it < 0.0 }.sum()
        val currencyKey = accountKey?.let { lookups.accountCurrencies[it] } ?: wallet.baseCurrencyKey
        val selectedPart =
            if (selectedTxnOrdinals.isEmpty()) "" else ", ${selectedTransactions.size} selected"
        return "${filteredTransactions.size} transactions$selectedPart, " +
            "avg: ${formatMoney(average, wallet, currencyKey)}, " +
            "sum: ${formatMoney(sum, wallet, currencyKey)} " +
            "(${formatMoney(income, wallet, currencyKey)} - ${formatMoney(expense, wallet, currencyKey)})"
    }

    private fun statusCell(txn: Transaction): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            when {
                addedOrdinals.contains(txn.ordinal) -> {
                    addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_status_added_homebank)
                        contentDescription = "Added"
                    }, LinearLayout.LayoutParams(dp(16), dp(16)))
                }
                dirtyOrdinals.contains(txn.ordinal) -> {
                    addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_status_edited_homebank)
                        contentDescription = "Edited"
                    }, LinearLayout.LayoutParams(dp(16), dp(16)))
                }
            }
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(TxnColumn.FLAG.width), -2)
        }

    private fun statusIconCell(txn: Transaction, width: Int): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            if (txn.flags and HomeBankFlags.OF_REMIND != 0) {
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_remind_homebank)
                    contentDescription = "Reminder"
                }, LinearLayout.LayoutParams(dp(16), dp(16)))
            }
            statusIcon(txn.status)?.let { statusRes ->
                addView(ImageView(context).apply {
                    setImageResource(statusRes)
                    contentDescription = statusLabel(txn.status).ifBlank { "Status" }
                }, LinearLayout.LayoutParams(dp(16), dp(16)))
            }
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun payNumberCell(txn: Transaction, width: Int): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val icon = if (txn.isTransfer) R.drawable.ic_account_transfer_homebank else paymentIcon(txn.payMode)
            if (txn.isTransfer || txn.payMode != HomeBankFlags.PAYMODE_NONE) {
                addView(ImageView(context).apply {
                    setImageResource(icon)
                    contentDescription = "Payment"
                }, LinearLayout.LayoutParams(dp(16), dp(16)))
            }
            addView(TextView(context).apply {
                text = txn.number
                textSize = 13f
                setTextColor(COLOR_TEXT)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(3), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun amountCell(value: Double?, wallet: HomeBankWallet, txn: Transaction, width: Int): View =
        TextView(this).apply {
            text = value?.let { formatMoney(abs(it), wallet, wallet.account(txn.accountKey)?.currencyKey ?: wallet.baseCurrencyKey) }.orEmpty()
            textSize = 14f
            gravity = Gravity.END
            setPadding(dp(4), 0, dp(14), 0)
            setTextColor(if (value == null) COLOR_MUTED else amountColor(value))
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun balanceCell(value: Double?, wallet: HomeBankWallet, txn: Transaction, width: Int): View =
        TextView(this).apply {
            text = value?.let { formatMoney(it, wallet, wallet.account(txn.accountKey)?.currencyKey ?: wallet.baseCurrencyKey) }.orEmpty()
            textSize = 14f
            gravity = Gravity.END
            setPadding(dp(4), 0, dp(14), 0)
            setTextColor(amountColor(value ?: 0.0))
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun tableHeader(textValue: String, width: Int, gravityValue: Int = Gravity.START): View =
        TextView(this).apply {
            text = textValue
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(COLOR_MUTED)
            gravity = gravityValue
            setPadding(dp(4), 0, if (gravityValue == Gravity.END || gravityValue == Gravity.RIGHT) dp(14) else dp(4), 0)
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun columnWidth(key: String, defaultWidth: Int): Int =
        temporaryColumnWidths.getOrPut(key) { defaultWidth }

    private fun resetResizableColumns(prefix: String) {
        temporaryColumnWidths.keys.removeAll { it.startsWith(prefix) }
        resizableColumnViews.keys.removeAll { it.startsWith(prefix) }
    }

    private fun clearResizableColumnViews(prefix: String) {
        resizableColumnViews.keys.filter { it.startsWith(prefix) }.forEach { resizableColumnViews.remove(it) }
    }

    private fun registerResizableColumn(view: View, key: String, defaultWidth: Int): View {
        val width = columnWidth(key, defaultWidth)
        view.layoutParams = LinearLayout.LayoutParams(dp(width), view.layoutParams?.height ?: -2)
        resizableColumnViews.getOrPut(key) { mutableListOf() }.add(view)
        return view
    }

    private fun resizeColumn(key: String, width: Int) {
        val bounded = width.coerceIn(48, 420)
        temporaryColumnWidths[key] = bounded
        resizableColumnViews[key].orEmpty().forEach { view ->
            view.layoutParams = (view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(dp(bounded), -2)).apply {
                this.width = dp(bounded)
                weight = 0f
            }
            view.requestLayout()
        }
    }

    private fun tableHeaderButton(
        textValue: String,
        width: Int,
        gravityValue: Int = Gravity.START,
        resizeKey: String? = null,
        action: () -> Unit,
    ): View =
        TextView(this).apply {
            text = textValue
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(COLOR_MUTED)
            gravity = gravityValue
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(4), 0, if (gravityValue == Gravity.END || gravityValue == Gravity.RIGHT) dp(14) else dp(4), 0)
            if (resizeKey == null) {
                setOnClickListener { action() }
            } else {
                var downX = 0f
                var startWidth = width
                var dragging = false
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                            downX = event.rawX
                            startWidth = columnWidth(resizeKey, width)
                            dragging = false
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val delta = ((event.rawX - downX) / resources.displayMetrics.density).toInt()
                            if (kotlin.math.abs(delta) >= 4) dragging = true
                            if (dragging) resizeColumn(resizeKey, startWidth + delta)
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!dragging) action()
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            view.performClick()
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                            true
                        }
                        else -> false
                    }
                }
            }
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
            if (resizeKey != null) registerResizableColumn(it, resizeKey, width)
        }

    private fun tableIconHeader(icon: Int, label: String, action: () -> Unit): View =
        ImageButton(this).apply {
            setImageResource(icon)
            contentDescription = label
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            setOnClickListener { action() }
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(TxnColumn.FLAG.width), dp(24))
        }

    private fun tableText(textValue: String, width: Int, color: Int): View =
        TextView(this).apply {
            text = textValue
            textSize = 14f
            setTextColor(color)
            setSingleLine(true)
            setPadding(dp(4), 0, dp(4), 0)
            ellipsize = TextUtils.TruncateAt.END
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(width), -2)
        }

    private fun formRow(label: String, view: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(TextView(context).apply {
                text = label
                textSize = 14f
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(0, 0, dp(8), 0)
                setTextColor(COLOR_TEXT)
            }, LinearLayout.LayoutParams(dp(92), -2))
            addView(view, LinearLayout.LayoutParams(0, -2, 1f))
        }

    private fun dateFilterBox(edit: EditText): View =
        inputWithIcon(edit, R.drawable.ic_calendar_homebank, "Calendar") { showDatePicker(edit) }

    private fun inputWithIcon(edit: EditText, icon: Int, label: String, action: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(edit, LinearLayout.LayoutParams(0, -2, 1f))
            addView(compactIconButton(icon, label, action))
        }

    private fun dialogBuilder(): AlertDialog.Builder =
        AlertDialog.Builder(
            this,
            if (nightMode) R.style.HomebankDialogThemeDark else R.style.HomebankDialogThemeLight,
        )

    private fun configureDialogForIme(dialog: AlertDialog, scrollContainer: View, vararg fields: View) {
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        fields.forEach { field ->
            field.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    scrollContainer.postDelayed({
                        field.requestRectangleOnScreen(
                            android.graphics.Rect(0, 0, field.width, field.height + dp(180)),
                            true,
                        )
                    }, 180L)
                    if (field is AutoCompleteTextView) {
                        field.post { filterAndShowSuggestions(field) }
                    }
                }
            }
        }
    }

    private fun showUnsavedEditorDialog(onDiscard: () -> Unit, onSave: () -> Unit) {
        dialogBuilder()
            .setTitle("Unsaved changes")
            .setMessage("Save your changes before leaving the editor?")
            .setNeutralButton("Discard") { _, _ -> onDiscard() }
            .setNegativeButton("Stay", null)
            .setPositiveButton("Save") { _, _ -> onSave() }
            .show()
    }

    private fun filterAndShowSuggestions(field: AutoCompleteTextView) {
        val filterable = field.adapter as? android.widget.Filterable ?: return
        filterable.filter.filter(field.text) { count ->
            field.post {
                val onlyExactMatch = count == 1 &&
                    field.adapter.getItem(0)?.toString()?.trim()
                        ?.equals(field.text.toString().trim(), ignoreCase = true) == true
                if (count > 0 && !onlyExactMatch && field.hasFocus()) field.showDropDown() else field.dismissDropDown()
            }
        }
    }

    private fun showDatePicker(target: EditText) {
        val initial = runCatching { parseDate(target.text.toString()) }.getOrDefault(LocalDate.now())
        DatePickerDialog(this, if (nightMode) R.style.HomebankDialogThemeDark else R.style.HomebankDialogThemeLight, { _, year, month, day ->
            target.setText(formatDate(LocalDate.of(year, month + 1, day)))
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    private fun input(hintValue: String, value: String): EditText =
        EditText(this).apply {
            hint = hintValue
            setText(value)
            setSingleLine(true)
            textSize = 15f
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            setSelectAllOnFocus(false)
        }

    private fun configureAmountInput(edit: EditText, onCalculated: () -> Unit = {}) {
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        edit.imeOptions = EditorInfo.IME_ACTION_DONE

        fun calculate(showError: Boolean): Boolean {
            val raw = edit.text.toString()
            if (raw.isBlank()) return false
            val value = parseAmountInputOrNull(raw)
            if (value == null) {
                if (showError) toast("Invalid amount")
                return false
            }
            val formatted = formatDecimal(value)
            if (raw != formatted) {
                edit.setText(formatted)
                edit.setSelection(edit.text.length)
            }
            onCalculated()
            return true
        }

        edit.setOnEditorActionListener { _, actionId, event ->
            val enter = actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
            if (enter) {
                calculate(showError = true)
                true
            } else {
                false
            }
        }
        edit.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) calculate(showError = false)
        }
    }

    private fun autoInput(
        hintValue: String,
        value: String,
        suggestions: List<String>,
        showSuggestionsWhenEmpty: Boolean = true,
    ): AutoCompleteTextView {
        val field = AutoCompleteTextView(this).apply {
            hint = hintValue
            setText(value)
            setSingleLine(true)
            textSize = 15f
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_MUTED)
            threshold = if (showSuggestionsWhenEmpty) 0 else 1
            setDropDownBackgroundDrawable(android.graphics.drawable.ColorDrawable(COLOR_DROPDOWN))
        }
        field.setAdapter(FullTextAdapter(
                this@MainActivity,
                suggestions.sortedWith(String.CASE_INSENSITIVE_ORDER),
                COLOR_TEXT,
                COLOR_DROPDOWN,
                showSuggestionsWhenEmpty,
            ) { count ->
                field.post {
                    val onlyExactMatch = count == 1 &&
                        field.adapter.getItem(0)?.toString()?.trim()
                            ?.equals(field.text.toString().trim(), ignoreCase = true) == true
                    if (count > 0 && !onlyExactMatch) {
                        field.dropDownHeight = minOf(dp(220), dp(48) * count)
                    } else {
                        field.dismissDropDown()
                    }
                }
            })
        field.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) filterAndShowSuggestions(field)
            }
        field.setOnClickListener {
                filterAndShowSuggestions(field)
            }
        return field
    }

    private fun accountInput(wallet: HomeBankWallet, selectedKey: Int): AutoCompleteTextView {
        val choices = accountItems(wallet, selectedKey).map { it.second }
        val selectedName = wallet.account(selectedKey)?.name.orEmpty()
        return autoInput("Account", selectedName, choices)
    }

    private fun accountKeyFromInput(wallet: HomeBankWallet, input: AutoCompleteTextView, label: String): Int {
        val typed = input.text.toString().trim()
        val match = wallet.accounts.firstOrNull { it.name.equals(typed, ignoreCase = true) }
        if (match == null || (prefHideClosedAccountChoices() && match.isClosed)) {
            error("$label must be an existing open account")
        }
        return match.key
    }

    private fun horizontal(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        }

    private fun horizontalWeighted(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        }

    private fun keySpinner(items: List<Pair<Int, String>>, selectedKey: Int, includeEmpty: Boolean = false): KeySpinner {
        val source = if (includeEmpty) listOf(0 to "(none)") + items else items
        val spinner = Spinner(this)
        spinner.adapter = ThemedStringAdapter(this, source.map { it.second }, COLOR_TEXT, COLOR_DROPDOWN)
        spinner.setPopupBackgroundDrawable(android.graphics.drawable.ColorDrawable(COLOR_DROPDOWN))
        spinner.setSelection(source.indexOfFirst { it.first == selectedKey }.takeIf { it >= 0 } ?: 0)
        return KeySpinner(spinner, source)
    }

    private fun keySpinnerWithIcons(
        items: List<Pair<Int, String>>,
        selectedKey: Int,
        iconForKey: (Int) -> Int,
    ): KeySpinner {
        val spinner = Spinner(this)
        spinner.setPopupBackgroundDrawable(android.graphics.drawable.ColorDrawable(COLOR_DROPDOWN))
        spinner.adapter = object : ArrayAdapter<Pair<Int, String>>(this, android.R.layout.simple_spinner_dropdown_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                iconSpinnerView(position)

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                iconSpinnerView(position)

            private fun iconSpinnerView(position: Int): TextView =
                TextView(this@MainActivity).apply {
                    val item = getItem(position) ?: (0 to "")
                    text = item.second
                    textSize = 15f
                    setTextColor(COLOR_TEXT)
                    setBackgroundColor(COLOR_DROPDOWN)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    setCompoundDrawablesWithIntrinsicBounds(iconForKey(item.first), 0, 0, 0)
                    compoundDrawablePadding = dp(8)
                }
        }
        spinner.setSelection(items.indexOfFirst { it.first == selectedKey }.takeIf { it >= 0 } ?: 0)
        return KeySpinner(spinner, items)
    }

    private fun primaryButton(textValue: String, action: () -> Unit): Button =
        Button(this).apply {
            text = textValue
            isAllCaps = false
            setOnClickListener { action() }
        }

    private fun iconTextButton(icon: Int, label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
            compoundDrawablePadding = dp(6)
            setOnClickListener { action() }
        }

    private fun iconButton(icon: Int, label: String, action: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(icon)
            contentDescription = label
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            adjustViewBounds = true
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(44))
        }

    private fun compactIconButton(icon: Int, label: String, action: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(icon)
            contentDescription = label
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            adjustViewBounds = true
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }

    private fun statusIconButton(icon: Int, label: String, action: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(icon)
            contentDescription = label
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            adjustViewBounds = true
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }

    private fun simpleWatcher(after: () -> Unit): TextWatcher =
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = after()
        }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2)

    private fun amountColor(value: Double): Int =
        if (value < -0.00001) COLOR_EXPENSE else COLOR_INCOME

    private fun formatMoney(value: Double, wallet: HomeBankWallet, currencyKey: Int): String {
        val currency = wallet.currency(currencyKey) ?: wallet.currency(wallet.baseCurrencyKey)
        val symbol = currency?.symbol ?: ""
        return "%.${currency?.fractionDigits ?: 2}f %s".format(Locale.US, value, symbol)
    }

    private fun formatDecimal(value: Double): String =
        "%.2f".format(Locale.US, value)

    private fun formatDate(value: LocalDate): String =
        value.toString()

    private fun parseDate(value: String): LocalDate =
        LocalDate.parse(value.trim())

    private fun formatDateTime(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis)
            .atZone(ZoneId.systemDefault())
            .format(DATE_TIME_FORMAT)

    private fun parseAmountInput(text: String): Double =
        parseAmountInputOrNull(text) ?: error("Invalid amount")

    private fun parseAmountInputOrNull(text: String): Double? {
        val normalized = text.trim().replace(',', '.')
        if (normalized.isBlank()) return 0.0
        normalized.toDoubleOrNull()?.let { return it }
        return runCatching { AmountParser(normalized).parse() }.getOrNull()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class TypePicker(initial: TxnType) {
        private val expenseId = View.generateViewId()
        private val incomeId = View.generateViewId()
        private val transferId = View.generateViewId()
        var onChange: (() -> Unit)? = null
        val view = RadioGroup(this@MainActivity).apply {
            orientation = RadioGroup.HORIZONTAL
            gravity = Gravity.CENTER
            addView(RadioButton(context).apply {
                id = expenseId
                text = "Expense"
            })
            addView(RadioButton(context).apply {
                id = incomeId
                text = "Income"
            })
            addView(RadioButton(context).apply {
                id = transferId
                text = "Transfer"
            })
            check(when (initial) {
                TxnType.EXPENSE -> expenseId
                TxnType.INCOME -> incomeId
                TxnType.TRANSFER -> transferId
            })
            setOnCheckedChangeListener { _, _ -> onChange?.invoke() }
        }
        val selectedType: TxnType
            get() = when (view.checkedRadioButtonId) {
                incomeId -> TxnType.INCOME
                transferId -> TxnType.TRANSFER
                else -> TxnType.EXPENSE
            }
    }

    private inner class StatusPicker(initial: Int, initialReminder: Boolean) {
        var selectedKey: Int = initial
        var remind: Boolean = initialReminder
        val flagBits: Int get() = if (remind) HomeBankFlags.OF_REMIND else 0
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        private val buttons = mutableListOf<Pair<Int, View>>()
        private val remindButton = statusIconButton(R.drawable.ic_remind_homebank, "Reminder") {
            remind = !remind
            refresh()
        }

        init {
            addStatus(HomeBankFlags.TXN_STATUS_NONE, R.drawable.ic_status_none_homebank, "(none)")
            addStatus(HomeBankFlags.TXN_STATUS_CLEARED, R.drawable.ic_status_clear_homebank, "Cleared")
            addStatus(HomeBankFlags.TXN_STATUS_RECONCILED, R.drawable.ic_status_recon_homebank, "Reconciled")
            addStatus(HomeBankFlags.TXN_STATUS_VOID, R.drawable.ic_status_void_homebank, "Void")
            view.addView(remindButton)
            refresh()
        }

        private fun addStatus(key: Int, icon: Int, label: String) {
            val button = statusIconButton(icon, label) { selectedKey = key; refresh() }
            view.addView(button)
            buttons += key to button
        }

        private fun refresh() {
            buttons.forEach { (key, button) ->
                button.alpha = if (key == selectedKey) 1f else 0.45f
                button.setBackgroundColor(if (key == selectedKey) COLOR_SELECTED else Color.TRANSPARENT)
            }
            remindButton.alpha = if (remind) 1f else 0.45f
            remindButton.setBackgroundColor(if (remind) COLOR_SELECTED else Color.TRANSPARENT)
        }
    }

    private class ThemedStringAdapter(
        private val activity: Activity,
        values: List<String>,
        private val textColor: Int,
        private val backgroundColor: Int,
        private val collapsedBackgroundColor: Int = backgroundColor,
    ) : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_dropdown_item, values) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            textView(position, collapsedBackgroundColor)

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
            textView(position, backgroundColor)

        private fun textView(position: Int, itemBackgroundColor: Int): TextView = TextView(activity).apply {
            text = getItem(position).orEmpty()
            textSize = 15f
            setTextColor(textColor)
            setBackgroundColor(itemBackgroundColor)
            setPadding(12.dp(activity), 10.dp(activity), 36.dp(activity), 10.dp(activity))
            gravity = Gravity.CENTER_VERTICAL
        }

        private fun Int.dp(context: Activity): Int =
            (this * context.resources.displayMetrics.density).toInt()
    }

    private class FullTextAdapter(
        activity: Activity,
        private val allItems: List<String>,
        private val textColor: Int,
        private val backgroundColor: Int,
        private val showSuggestionsWhenEmpty: Boolean = true,
        private val onResultCountChanged: (Int) -> Unit = {},
    ) : ArrayAdapter<String>(activity, android.R.layout.simple_dropdown_item_1line, allItems.toMutableList()) {
        private val owner = activity

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = suggestionView(position)

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View = suggestionView(position)

        private fun suggestionView(position: Int): TextView = TextView(owner).apply {
            text = getItem(position).orEmpty()
            textSize = 15f
            setTextColor(textColor)
            setBackgroundColor(backgroundColor)
            val padding = (12 * owner.resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }

        override fun getFilter(): Filter =
            object : Filter() {
                override fun performFiltering(constraint: CharSequence?): FilterResults {
                    val needle = constraint?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    val values = if (needle.isBlank() && !showSuggestionsWhenEmpty) {
                        emptyList()
                    } else if (needle.isBlank()) {
                        allItems
                    } else {
                        allItems.filter { it.lowercase(Locale.ROOT).contains(needle) }
                    }.take(80)
                    return FilterResults().apply {
                        count = values.size
                        this.values = values
                    }
                }

                @Suppress("UNCHECKED_CAST")
                override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                    clear()
                    addAll(results?.values as? List<String> ?: emptyList())
                    notifyDataSetChanged()
                    onResultCountChanged(count)
                }
            }
    }

    private class AmountParser(private val source: String) {
        private var index = 0

        fun parse(): Double {
            val value = expression()
            skipSpaces()
            if (index != source.length) error("Unexpected amount token")
            return value
        }

        private fun expression(): Double {
            var value = term()
            while (true) {
                skipSpaces()
                value = when {
                    consume('+') -> value + term()
                    consume('-') -> value - term()
                    else -> return value
                }
            }
        }

        private fun term(): Double {
            var value = factor()
            while (true) {
                skipSpaces()
                value = when {
                    consume('*') -> value * factor()
                    consume('/') -> value / factor()
                    else -> return value
                }
            }
        }

        private fun factor(): Double {
            skipSpaces()
            if (consume('+')) return factor()
            if (consume('-')) return -factor()
            if (consume('(')) {
                val nested = expression()
                if (!consume(')')) error("Missing closing parenthesis")
                return nested
            }
            val start = index
            while (index < source.length && (source[index].isDigit() || source[index] == '.')) index++
            if (start == index) error("Expected number")
            return source.substring(start, index).toDouble()
        }

        private fun consume(ch: Char): Boolean {
            skipSpaces()
            if (index < source.length && source[index] == ch) {
                index++
                return true
            }
            return false
        }

        private fun skipSpaces() {
            while (index < source.length && source[index].isWhitespace()) index++
        }
    }

    data class KeySpinner(val spinner: Spinner, val items: List<Pair<Int, String>>) {
        fun selectedKey(): Int = items.getOrNull(spinner.selectedItemPosition)?.first ?: 0
    }

    private data class ToolAction(val icon: Int, val label: String, val action: () -> Unit)
    private data class AccountGroupView(val title: String, val accounts: List<Account>)
    private data class ReportAmounts(val expense: Double, val income: Double, val total: Double) {
        val isZero: Boolean get() = abs(expense) < 0.00001 && abs(income) < 0.00001 && abs(total) < 0.00001

        fun plusAmount(amount: Double): ReportAmounts =
            if (amount < 0.0) copy(expense = expense + abs(amount), total = total + amount)
            else copy(income = income + amount, total = total + amount)

        operator fun plus(other: ReportAmounts): ReportAmounts =
            ReportAmounts(expense + other.expense, income + other.income, total + other.total)

        companion object {
            val ZERO = ReportAmounts(0.0, 0.0, 0.0)
        }
    }
    private data class CategoryReportRow(
        val key: Int,
        val name: String,
        val depth: Int,
        val hasChildren: Boolean,
        val amounts: ReportAmounts,
    )
    private data class ReportQuery(val wallet: HomeBankWallet, val revision: Long, val from: String,
        val to: String, val includeTransfers: Boolean, val filter: StoredFilter?)
    private data class ReportData(val transactions: List<Transaction>, val direct: Map<Int, ReportAmounts>)
    private data class CategoryReport(val rows: List<CategoryReportRow>, val total: ReportAmounts)
    private data class ReportDetail(
        val transaction: Transaction,
        val splits: List<SplitLine>,
        val amount: Double,
    )

    private enum class Screen { OPEN, ACCOUNTS, TRANSACTIONS, REPORT }
    private enum class GroupBy { TYPE, GROUP, INSTITUTION }
    private enum class TxnType { EXPENSE, INCOME, TRANSFER }
    private enum class ReportSort { CATEGORY, EXPENSE, INCOME, TOTAL }
    private enum class ReportDetailSort { ACCOUNT, DATE, PAYEE, CATEGORY, STATUS, AMOUNT, TAGS, MEMO }
    private enum class ReportDetailColumn(
        val label: String,
        val width: Int,
        val gravity: Int,
        val sort: ReportDetailSort,
    ) {
        ACCOUNT("Account", 132, Gravity.START, ReportDetailSort.ACCOUNT),
        DATE("Date", 96, Gravity.START, ReportDetailSort.DATE),
        PAYEE("Payee", 152, Gravity.START, ReportDetailSort.PAYEE),
        CATEGORY("Category", 190, Gravity.START, ReportDetailSort.CATEGORY),
        STATUS("St.", 54, Gravity.CENTER, ReportDetailSort.STATUS),
        AMOUNT("Amount", 100, Gravity.END, ReportDetailSort.AMOUNT),
        TAGS("Tags", 100, Gravity.START, ReportDetailSort.TAGS),
        MEMO("Memo", 190, Gravity.START, ReportDetailSort.MEMO),
    }
    private class TransactionViewHolder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

    private data class TransactionLookups(
        val accountNames: Map<Int, String>,
        val accountCurrencies: Map<Int, Int>,
        val payeeNames: Map<Int, String>,
        val categoryNames: Map<Int, String>,
    ) {
        companion object {
            fun from(wallet: HomeBankWallet): TransactionLookups = TransactionLookups(
                accountNames = wallet.accounts.associate { it.key to it.name },
                accountCurrencies = wallet.accounts.associate { it.key to it.currencyKey },
                payeeNames = wallet.payees.associate { it.key to it.name },
                categoryNames = wallet.categories.associate { it.key to it.fullName },
            )
        }
    }

    private enum class TxnSort { FLAG, DATE, PAY_NUMBER, PAYEE, CATEGORY, TAGS, STATUS, ACCOUNT, EXPENSE, INCOME, BALANCE, MEMO }
    private enum class TxnColumn(
        val label: String,
        val dialogLabel: String,
        val width: Int,
        val gravity: Int,
        val sort: TxnSort,
        val defaultVisible: Boolean,
    ) {
        FLAG("", "Edited", 28, Gravity.CENTER, TxnSort.FLAG, true),
        DATE("Date", "Date", 96, Gravity.START, TxnSort.DATE, true),
        PAY_NUMBER("Pay/Number", "Pay./Number", 92, Gravity.START, TxnSort.PAY_NUMBER, true),
        PAYEE("Payee", "Payee", 132, Gravity.START, TxnSort.PAYEE, true),
        CATEGORY("Category", "Category", 156, Gravity.START, TxnSort.CATEGORY, true),
        TAGS("Tags", "Tags", 80, Gravity.START, TxnSort.TAGS, false),
        STATUS("St.", "St.", 54, Gravity.CENTER, TxnSort.STATUS, true),
        ACCOUNT("Account", "Account", 140, Gravity.START, TxnSort.ACCOUNT, false),
        EXPENSE("Expense", "Expense", 92, Gravity.END, TxnSort.EXPENSE, true),
        INCOME("Income", "Income", 92, Gravity.END, TxnSort.INCOME, true),
        BALANCE("Balance", "Balance", 112, Gravity.END, TxnSort.BALANCE, true),
        MEMO("Memo", "Memo", 168, Gravity.START, TxnSort.MEMO, true),
    }

    companion object {
        private val DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)

        private const val REQ_OPEN_XHB = 10
        private const val REQ_EXPORT_QIF = 11
        private const val REQ_SCAN_CAMERA = 12
        private const val REQ_APP_AUTH = 13
        private const val REQ_SAVE_AS_XHB = 14
        private const val REQ_WRITE_ACCESS_XHB = 15
        private const val REQ_SYNC_FOLDER = 16
        private const val PREF_SYNC_FOLDER = "sync_folder_uri"
        private const val PREF_BOUND_FILE_URI = "sync_bound_file_uri"
        private const val PREF_BOUND_FILE_NAME = "sync_bound_file_name"
        private const val PREF_BOUND_FOLDER = "sync_bound_folder_uri"
        private const val PREF_LAST_URI = "last_file_uri"
        private const val PREF_TXN_COLUMNS = "transaction_columns"
        private const val PREF_HIDE_CLOSED_CHOICES = "hide_closed_account_choices"
        private const val PREF_AUTOCOMPLETE = "autocomplete_history"
        private const val PREF_HISTORY_MONTHS = "history_months"
        private const val PREF_HISTORY_DAYS = "history_days"
        private const val PREF_HIDDEN_PAYMENT_MODES = "hidden_payment_modes"
        private const val PREF_APP_LOCK = "app_lock"
        private const val PREF_UNLOCK_VALIDITY_MINUTES = "unlock_validity_minutes"
        private const val PREF_NIGHT_MODE = "night_mode"
        private const val PREF_FOLLOW_SYSTEM_THEME = "follow_system_theme"
        private const val PREF_REPORT_FROM = "report_from"
        private const val PREF_REPORT_TO = "report_to"
        private const val PREF_REPORT_INCLUDE_TRANSFERS = "report_include_transfers"
        private const val PREF_REPORT_SORT = "report_sort"
        private const val PREF_REPORT_SORT_ASCENDING = "report_sort_ascending"
        private const val PREF_REPORT_FILTER = "report_filter"
        private const val PREF_REPORT_DETAILS = "report_details"
        private const val PREF_REPORT_DETAIL_SORT = "report_detail_sort"
        private const val PREF_REPORT_DETAIL_SORT_ASCENDING = "report_detail_sort_ascending"
        private const val PREF_REPORT_DETAIL_COLUMNS = "report_detail_columns"
        private const val PREF_REPORT_DETAIL_TAGS_MIGRATED = "report_detail_tags_migrated"
        private const val PREF_RECOVERY_URI = "recovery_uri"
        private const val PREF_RECOVERY_SOURCE_SIZE = "recovery_source_size"
        private const val PREF_RECOVERY_SOURCE_HASH = "recovery_source_hash"
        private const val PREF_RECOVERY_ADDED = "recovery_added_ordinals"
        private const val PREF_RECOVERY_DIRTY = "recovery_dirty_ordinals"
        private const val RECOVERY_FILE_NAME = "unsaved-recovery.xhb"
        private val recoveryExecutor = Executors.newSingleThreadExecutor()
        private val walletSaveExecutor = Executors.newSingleThreadExecutor()
        private val recoveryGeneration = java.util.concurrent.atomic.AtomicLong()
        private var recoveryJob: Future<*>? = null
        private const val TRANSACTION_FILTER_DELAY_MS = 500L

    }
}
