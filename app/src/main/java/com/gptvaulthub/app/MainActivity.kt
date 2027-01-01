package com.gptvaulthub.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.math.abs

class MainActivity : AppCompatActivity(), RouterWorkspaceController.RouterHost,
    WebViewVaultController.Callbacks {

    private lateinit var db: AccountDbHelper
    private lateinit var sessions: SessionManager
    private lateinit var web: WebViewVaultController
    private lateinit var router: RouterWorkspaceController
    private lateinit var mascot: OctopusMascotAndFaqManager
    private lateinit var colors: ThemeManager.Palette

    private lateinit var root: FrameLayout
    private lateinit var shell: LinearLayout
    private lateinit var header: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var downloadButton: Button
    private lateinit var actionBar: LinearLayout
    private lateinit var statusBox: LinearLayout
    private lateinit var webFrame: FrameLayout
    private lateinit var routerBox: LinearLayout
    private lateinit var orb: OctopusMascotOrbView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val liveStates = mutableMapOf<Long, AccountLiveState>()

    private var activeAccount: Account? = null
    private var cookieOwnerId: Long? = null
    private var localStorageJson = "{}"
    private var routerActive = false
    private var unlocked = false
    private var switching = false
    private var countdownView: TextView? = null

    private var pendingShare: Pair<String, List<Uri>>? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var mediaResult: ((Boolean) -> Unit)? = null
    private var pickerAccountId: Long? = null

    private val notificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val storageLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) toast("Izin penyimpanan ditolak: unduhan tidak bisa disimpan.")
        }

    private val mediaLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            mediaResult?.invoke(result.isNotEmpty() && result.values.all { it })
            mediaResult = null
        }

    private val fileUploadLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val clip = result.data?.clipData
            val uris: Array<Uri>? = if (result.resultCode == RESULT_OK && clip != null) {
                Array(clip.itemCount) { clip.getItemAt(it).uri }
            } else {
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            }
            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }

    private val orchestratorFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            uris.forEach { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            if (uris.isNotEmpty()) router.addFiles(pickerAccountId, uris)
        }

    private val backupOpenLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) askImportMode(uri)
        }

    private val ticker = object : Runnable {
        override fun run() {
            activeAccount?.let { countdownView?.text = countdownText(it) }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        db = AccountDbHelper(this)
        ThemeManager.applyMode(this, db.setting("theme_mode").ifBlank { ThemeManager.MODE_SYSTEM })
        super.onCreate(savedInstanceState)
        colors = ThemeManager.palette(this, db)
        sessions = SessionManager(db, this)
        web = WebViewVaultController(this, db, sessions, scope, mainHandler, this)
        mascot = OctopusMascotAndFaqManager(this, db, scope)
        buildShell()
        router = RouterWorkspaceController(this, db, sessions, scope, mainHandler, routerBox, this)
        repaint()
        installBackHandler()
        if (savedInstanceState == null) readShareIntent(intent)
        gateThenStart()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readShareIntent(intent)
        if (unlocked) deliverShare()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        repaint()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(ticker)
        mainHandler.post(ticker)
        if (unlocked) {
            db.refreshExpiredLimits()
            renderTabs()
            renderStatus()
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(ticker)
        if (unlocked) persistState()
        super.onPause()
    }

    override fun onDestroy() {
        router.destroy()
        mascot.clearBlurAndOverlaySafely()
        mainHandler.removeCallbacksAndMessages(null)
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        web.closePopup(webFrame)
        web.destroyWebViews(webFrame)
        orb.animate().cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun persistState() {
        val owner = cookieOwnerId
        if (owner != null && !router.isBatchRunning) {
            web.captureLocalStorageNow { value: String ->
                if (cookieOwnerId == owner) {
                    localStorageJson = value
                    sessions.captureSession(owner, value)
                    writeSnapshot()
                }
            }
        }
        writeSnapshot()
    }

    private fun writeSnapshot() {
        if (db.accounts().isNotEmpty()) PrivateSessionVault.write(this, db.exportJson().toString())
    }

    private fun buildShell() {
        root = FrameLayout(this)
        shell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(shell, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(4))
        }
        tabs = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        }
        header.addView(tabScroll, LinearLayout.LayoutParams(0, -2, 1f))
        downloadButton = Button(this).apply {
            isAllCaps = false
            textSize = 11f
            setOnClickListener { openDownloads() }
        }
        header.addView(downloadButton, LinearLayout.LayoutParams(-2, dp(40)))
        shell.addView(header)

        actionBar = LinearLayout(this).apply { setPadding(dp(8), dp(2), dp(8), dp(4)) }
        shell.addView(actionBar)
        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        shell.addView(statusBox)
        webFrame = FrameLayout(this)
        shell.addView(webFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        routerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        shell.addView(routerBox, LinearLayout.LayoutParams(-1, 0, 1f))

        orb = OctopusMascotOrbView(this)
        root.addView(orb, FrameLayout.LayoutParams(dp(60), dp(60)))
        makeDraggable(orb)
        setContentView(root)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(view: View) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        view.setOnClickListener { showQuickSwitcher() }
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = target.x
                    startY = target.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val moveX = event.rawX - downX
                    val moveY = event.rawY - downY
                    if (abs(moveX) > slop || abs(moveY) > slop) dragging = true
                    if (dragging) {
                        val maxX = (root.width - target.width).coerceAtLeast(0).toFloat()
                        val maxY = (root.height - target.height).coerceAtLeast(0).toFloat()
                        target.x = (startX + moveX).coerceIn(0f, maxX)
                        target.y = (startY + moveY).coerceIn(0f, maxY)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val edge = if (target.x + target.width / 2f < root.width / 2f) 0f
                        else (root.width - target.width).toFloat()
                        target.animate().x(edge).setDuration(180L).start()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        target.performClick()
                    }
                }
            }
            true
        }
        root.post {
            view.x = (root.width - view.width).toFloat()
            view.y = root.height * 0.62f
        }
    }

    private fun repaint() {
        colors = ThemeManager.palette(this, db)
        ThemeManager.applyWindowBars(this, colors)
        root.setBackgroundColor(colors.background)
        header.setBackgroundColor(colors.surface)
        actionBar.setBackgroundColor(colors.surface)
        ThemeManager.stylePill(downloadButton, colors.successBg, colors.success, colors.success)
        orb.setPalette(colors)
        web.applyDarkMode(colors.isDark)
        renderTabs()
        renderActions()
        renderStatus()
        if (routerActive) router.render()
    }

    private fun toggleTheme() {
        val mode = ThemeManager.cycleMode(db)
        ThemeManager.applyMode(this, mode)
        repaint()
    }

    private fun renderActions() {
        actionBar.removeAllViews()
        fun add(caption: String, active: Boolean, weight: Float, onClick: () -> Unit) {
            val item = Button(this).apply {
                text = caption
                isAllCaps = false
                textSize = 11.5f
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(4), 0, dp(4), 0)
                ThemeManager.stylePill(
                    this, if (active) colors.accent else colors.card,
                    if (active) colors.background else colors.textPrimary, colors.border
                )
                setOnClickListener { onClick() }
            }
            actionBar.addView(item, LinearLayout.LayoutParams(0, dp(36), weight).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        add("Cari Chat", false, 1.3f) {
            DownloadAndSearchDialogs.showConversationSearch(this, db, colors) { accountId, url ->
                openChat(accountId, url)
            }
        }
        add("Router AI", routerActive, 1.3f) { showRouter(!routerActive) }
        add("Token Lab", false, 1.3f) { DownloadAndSearchDialogs.showTokenLabDialog(this, db, colors) }
        add(ThemeManager.modeIcon(db.setting("theme_mode"), colors.isDark), false, 0.7f) { toggleTheme() }
        add("Atur", false, 0.9f) { openSettings() }
    }

    private fun renderTabs() {
        tabs.removeAllViews()
        val hideLimited = db.setting("hide_limited_tabs") == "1"
        db.accounts().filter { !(hideLimited && it.isLimited) }.forEach { account ->
            val snap = GptTokenMeter.snapshot(account)
            val state = liveState(account.id)
            val caption = when {
                state == AccountLiveState.PROCESSING -> "⏳ ${account.label} • ${snap.usagePercent}%"
                state == AccountLiveState.DONE -> "✓ ${account.label} • ${snap.usagePercent}%"
                state == AccountLiveState.LIMITED || account.isLimited -> "● ${account.label} • Limit"
                hasSession(account) -> "● ${account.label} • ${snap.usagePercent}%"
                else -> "○ ${account.label}"
            }
            val (fill, ink, stroke) = ThemeManager.resolveTabColors(account.tabColor, colors.isDark)
            val selected = activeAccount?.id == account.id && !routerActive
            val tab = Button(this).apply {
                text = caption
                isAllCaps = false
                textSize = 11.5f
                if (selected) setTypeface(typeface, Typeface.BOLD)
                ThemeManager.stylePill(this, fill, ink, stroke, 18, if (selected) 3 else 1)
                setOnClickListener { selectAccount(account.id) }
                setOnLongClickListener {
                    accountMenu(account)
                    true
                }
            }
            tabs.addView(tab, LinearLayout.LayoutParams(-2, dp(40)).apply { setMargins(0, 0, dp(6), 0) })
        }
        val add = Button(this).apply {
            text = "+"
            minWidth = 0
            minimumWidth = 0
            ThemeManager.stylePill(this, colors.card, colors.accent, colors.accent)
            setOnClickListener { addAccount() }
        }
        tabs.addView(add, LinearLayout.LayoutParams(dp(44), dp(40)).apply { setMargins(0, 0, dp(6), 0) })
        downloadButton.text = "Folder Download (${db.downloads().size})"
    }

    private fun countdownText(account: Account): String {
        val remaining = (account.resetTs - System.currentTimeMillis()).coerceAtLeast(0L)
        if (remaining == 0L) return "Jendela ${account.windowHours}J segar"
        return "Reset %02d:%02d:%02d".format(
            remaining / 3_600_000L, remaining / 60_000L % 60L, remaining / 1000L % 60L
        )
    }

    private fun renderStatus() {
        statusBox.removeAllViews()
        countdownView = null
        val current = activeAccount ?: return
        val account = db.account(current.id) ?: return
        activeAccount = account
        if (routerActive) return
        val snap = GptTokenMeter.snapshot(account)
        val tint = when {
            snap.isLimited || snap.usagePercent >= 85 -> colors.danger
            snap.usagePercent >= 60 -> colors.warning
            else -> colors.success
        }
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setBackgroundColor(colors.surface)
        }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun addText(value: String, color: Int, size: Float): TextView {
            val view = TextView(this).apply {
                text = value
                textSize = size
                setTextColor(color)
            }
            info.addView(view)
            return view
        }
        addText(
            "⚡ ${snap.windowHours}J: ${snap.usagePercent}% • sisa ~${GptTokenMeter.formatCompactTokens(snap.remainingWeightedTokens)} tok",
            tint, 11.5f
        )
        countdownView = addText(countdownText(account), tint, 10.5f)
        addText(
            "🧠 ${snap.detectedModel} • ${snap.detectedEffort} • konteks ${GptTokenMeter.formatCompactTokens(snap.threadContextTokens)}\n📱 ${DeviceProfiles.resolve(account).displayName}",
            colors.textPrimary, 10.5f
        )
        line.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        val save = Button(this).apply {
            text = "Simpan Sesi"
            isAllCaps = false
            textSize = 11f
            ThemeManager.stylePill(this, colors.successBg, colors.success, colors.success)
            setOnClickListener { saveActiveSession() }
        }
        line.addView(save, LinearLayout.LayoutParams(-2, dp(36)))
        statusBox.addView(line)
    }

    private fun saveActiveSession() {
        val owner = cookieOwnerId
        if (owner == null || router.isBatchRunning) {
            toast("Buka akun dulu sebelum menyimpan sesi.")
            return
        }
        web.captureLocalStorageNow { value: String ->
            if (cookieOwnerId == owner) {
                localStorageJson = value
                sessions.captureSession(owner, value)
                toast("Sesi disimpan.")
                renderTabs()
            }
        }
    }

    private fun showRouter(show: Boolean) {
        routerActive = show
        routerBox.visibility = if (show) View.VISIBLE else View.GONE
        webFrame.visibility = if (show && !router.webPeek) View.GONE else View.VISIBLE
        if (show) router.render()
        renderTabs()
        renderActions()
        renderStatus()
        if (!show && cookieOwnerId == null && !router.isBatchRunning) {
            activeAccount?.let { selectAccount(it.id) }
        }
    }

    private fun selectAccount(accountId: Long, url: String = ChatGptDomScripts.NEW_CHAT_URL) {
        if (router.isBatchRunning) {
            toast("Tunggu atau Stop tugas Router dulu agar sesi tidak tercampur.")
            return
        }
        if (switching) return
        val target = db.account(accountId) ?: return
        if (routerActive) {
            routerActive = false
            routerBox.visibility = View.GONE
        }
        webFrame.visibility = View.VISIBLE
        val reuse = cookieOwnerId == target.id && web.activeWebView != null
        if (reuse) {
            if (url != ChatGptDomScripts.NEW_CHAT_URL) web.activeWebView?.loadUrl(url)
            activeAccount = target
            refreshChrome()
            deliverShare()
            return
        }
        switching = true
        val previous = cookieOwnerId
        fun proceed(previousStorage: String) {
            web.destroyWebViews(webFrame)
            cookieOwnerId = null
            sessions.switchAccount(previous, previousStorage, target) {
                switching = false
                if (!isDestroyed && !router.isBatchRunning) {
                    val fresh = db.account(target.id) ?: target
                    activeAccount = fresh
                    cookieOwnerId = fresh.id
                    localStorageJson = fresh.localStorageJson
                    web.createAndAttachWebView(webFrame, fresh, url)
                    web.applyDarkMode(colors.isDark)
                    refreshChrome()
                    deliverShare()
                }
            }
        }
        if (previous != null && web.activeWebView != null) {
            web.captureLocalStorageNow { value: String -> proceed(value) }
        } else {
            proceed(localStorageJson)
        }
    }

    private fun refreshChrome() {
        renderTabs()
        renderActions()
        renderStatus()
    }

    private fun addAccount() {
        SettingsAndAccountDialogs.showAddAccountDialog(this, db) { created ->
            renderTabs()
            selectAccount(created.id)
        }
    }

    private fun accountMenu(account: Account) {
        SettingsAndAccountDialogs.showAccountMenu(
            this, db, account,
            {
                SettingsAndAccountDialogs.showEditAccountDialog(this, db, account) { updated, reload ->
                    if (reload && cookieOwnerId == updated.id) {
                        web.destroyWebViews(webFrame)
                        cookieOwnerId = null
                        selectAccount(updated.id)
                    }
                    refreshChrome()
                }
            },
            {
                val saved = BackupJsonManager.exportAccountsToPublicDownloads(
                    this, db, setOf(account.id), false, account.label
                )
                toast(if (saved != null) "Diekspor ke Download." else "Ekspor gagal.")
                renderTabs()
            },
            { dropWebIfOwner(account.id) },
            {
                QuotaResetReceiver.cancel(this, account.id)
                liveStates.remove(account.id)
                dropWebIfOwner(account.id)
            },
            { refreshChrome() }
        )
    }

    private fun dropWebIfOwner(accountId: Long) {
        if (cookieOwnerId == accountId) {
            web.destroyWebViews(webFrame)
            cookieOwnerId = null
            localStorageJson = "{}"
            sessions.clearAllWebCookies()
        }
        if (activeAccount?.id == accountId && db.accounts().none { it.id == accountId }) activeAccount = null
        refreshChrome()
    }

    private fun openSettings() {
        SettingsAndAccountDialogs.showSettingsDialog(
            this, db, scope,
            {
                ThemeManager.applyMode(this, db.setting("theme_mode").ifBlank { ThemeManager.MODE_SYSTEM })
                repaint()
            },
            { onAccountsChanged() },
            { backupOpenLauncher.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        )
    }

    private fun askImportMode(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle("Pulihkan Backup")
            .setMessage("Gabungkan dengan data sekarang, atau ganti seluruhnya?")
            .setPositiveButton("Merge") { _, _ -> importBackup(uri, true) }
            .setNegativeButton("Replace") { _, _ -> importBackup(uri, false) }
            .setNeutralButton("Batal", null)
            .show()
    }

    private fun importBackup(uri: Uri, merge: Boolean) {
        BackupJsonManager.importFromUri(this, db, uri, merge).fold(
            onSuccess = { count ->
                toast("$count akun dipulihkan.")
                if (!merge) {
                    web.destroyWebViews(webFrame)
                    cookieOwnerId = null
                    activeAccount = null
                    liveStates.clear()
                }
                onAccountsChanged()
            },
            onFailure = { toast("Gagal impor: ${it.message}") }
        )
    }

    private fun openDownloads() {
        DownloadAndSearchDialogs.showDownloadFolder(this, db, scope, colors) { renderTabs() }
    }

    private fun showQuickSwitcher() {
        QuickSwitcherAndGuideDialogs.showQuickSwitcherGlassSheet(
            this, db, activeAccount?.id, routerActive,
            ::stateFor,
            ::pickFromSwitcher,
            { showRouter(true) },
            { openDownloads() },
            { DownloadAndSearchDialogs.showTokenLabDialog(this, db, colors) },
            { QuickSwitcherAndGuideDialogs.showModeGuideDialog(this, db) { showRouter(true) } },
            { mascot.showFaqDialog() },
            { toggleTheme() }
        )
    }

    private fun stateFor(accountId: Long): AccountLiveState = liveState(accountId)
    private fun stateFor(account: Account): AccountLiveState = liveState(account.id)
    private fun pickFromSwitcher(accountId: Long) = selectAccount(accountId)
    private fun pickFromSwitcher(account: Account) = selectAccount(account.id)

    private fun gateThenStart() {
        val pin = db.setting("app_pin")
        val biometric = db.setting("biometric_enabled") == "1"
        if (pin.isBlank() && !biometric) {
            startApp()
            return
        }
        shell.visibility = View.INVISIBLE
        orb.visibility = View.GONE

        val lock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(32), dp(32), dp(32), dp(32))
            setBackgroundColor(colors.background)
        }
        lock.addView(TextView(this).apply {
            text = "🔒 GPT Vault Hub"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(colors.textPrimary)
        })
        fun open() {
            root.removeView(lock)
            shell.visibility = View.VISIBLE
            orb.visibility = View.VISIBLE
            startApp()
        }
        if (pin.isNotBlank()) {
            val input = EditText(this).apply {
                hint = "PIN"
                gravity = Gravity.CENTER
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                setTextColor(colors.textPrimary)
                setHintTextColor(colors.textSecondary)
            }
            lock.addView(input, LinearLayout.LayoutParams(-1, -2))
            lock.addView(Button(this).apply {
                text = "Buka"
                ThemeManager.stylePill(this, colors.accent, colors.background, colors.accent)
                setOnClickListener {
                    if (input.text.toString() == pin) open() else input.error = "PIN salah"
                }
            })
        }
        if (biometric) {
            val ready = BiometricManager.from(this)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
            if (ready) {
                val prompt = BiometricPrompt(
                    this, ContextCompat.getMainExecutor(this),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (!unlocked) open()
                        }
                    })
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Buka GPT Vault Hub")
                    .setNegativeButtonText(if (pin.isBlank()) "Batal" else "Pakai PIN")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    .build()
                lock.addView(Button(this).apply {
                    text = "Gunakan Biometrik"
                    ThemeManager.stylePill(this, colors.card, colors.accent, colors.accent)
                    setOnClickListener { prompt.authenticate(info) }
                })
                lock.post { prompt.authenticate(info) }
            } else if (pin.isBlank()) {
                toast("Biometrik tidak tersedia, kunci dilewati. Pasang PIN di Atur.")
                root.post { open() }
            }
        }
        root.addView(lock, FrameLayout.LayoutParams(-1, -1))
    }

    private fun startApp() {
        unlocked = true
        requestStartupPermissions()
        BackupJsonManager.promptRestorePrivateSnapshotIfNeeded(this, db, sessions) {
            db.refreshExpiredLimits()
            val first = db.accounts().firstOrNull()
            refreshChrome()
            if (first != null) selectAccount(first.id)
            mascot.scheduleFreshLaunchGreeting(root, shell, orb)
        }
    }

    private fun requestStartupPermissions() {
        if (PublicDownloadManager.needsLegacyStoragePermission()) {
            if (!granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                storageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        } else if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun readShareIntent(source: Intent?) {
        val incoming = source ?: return
        val uris = mutableListOf<Uri>()
        when (incoming.action) {
            Intent.ACTION_SEND ->
                incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE ->
                incoming.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
            else -> return
        }
        val sharedText = incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        if (sharedText.isNotBlank() || uris.isNotEmpty()) pendingShare = sharedText to uris.toList()
    }

    private fun deliverShare() {
        val share = pendingShare ?: return
        if (routerActive) showRouter(false)
        if (web.activeWebView == null) {
            val current = activeAccount ?: db.accounts().firstOrNull()
            if (current == null) toast("Tambahkan akun dulu, konten disimpan sementara.")
            else if (!switching) selectAccount(current.id)
            return
        }
        pendingShare = null
        web.injectSharedContent(share.first, share.second)
    }

    private fun installBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    !unlocked -> moveTaskToBack(true)
                    web.popupWebView != null -> web.closePopup(webFrame)
                    routerActive -> showRouter(false)
                    web.canGoBack() -> web.goBack()
                    else -> moveTaskToBack(true)
                }
            }
        })
    }

    override fun palette(): ThemeManager.Palette = colors

    override fun hasSession(account: Account): Boolean =
        sessions.hasValidSessionCookies(account.cookiesJson)

    override fun liveState(accountId: Long): AccountLiveState =
        liveStates[accountId] ?: AccountLiveState.READY

    override fun setLiveState(accountId: Long, state: AccountLiveState) {
        liveStates[accountId] = state
        renderTabs()
    }

    override fun resetFinishedStates() {
        liveStates.entries.removeAll { it.value == AccountLiveState.DONE }
        renderTabs()
    }

    override fun webContainer(): FrameLayout = webFrame

    override fun isRouterActive(): Boolean = routerActive

    override fun prepareForBatch() {
        val owner = cookieOwnerId ?: return
        sessions.captureSession(owner, localStorageJson)
        cookieOwnerId = null
        web.destroyWebViews(webFrame)
    }

    override fun freezeSingleWebView() {
        cookieOwnerId = null
        web.destroyWebViews(webFrame)
    }

    override fun openChat(accountId: Long, url: String) {
        val safeUrl = if (url.startsWith(ChatGptDomScripts.BASE_URL)) url else ChatGptDomScripts.NEW_CHAT_URL
        selectAccount(accountId, safeUrl)
    }

    override fun pickFiles(accountId: Long?) {
        pickerAccountId = accountId
        orchestratorFileLauncher.launch(arrayOf("*/*"))
    }

    override fun onAccountsChanged() {
        db.refreshExpiredLimits()
        activeAccount = activeAccount?.let { current -> db.accounts().firstOrNull { it.id == current.id } }
        refreshChrome()
        if (routerActive) router.render()
    }

    override fun onTabsChanged() {
        renderTabs()
    }

    override fun onActiveStatusChanged(account: Account) {
        if (account.id == cookieOwnerId) {
            activeAccount = account
            renderStatus()
        }
    }

    override fun onLocalStorageChanged(value: String) {
        localStorageJson = value
    }

    override fun onAccountRateLimited(accountId: Long) {
        db.setLimited(accountId, true)
        db.account(accountId)?.let { QuotaResetReceiver.schedule(this, it.id, it.label, it.resetTs) }
        liveStates[accountId] = AccountLiveState.LIMITED
        refreshChrome()
    }

    override fun onComposerDraft(text: String) {
        web.injectPromptWithHumanDelay(text)
    }

    override fun onRequestFileChooser(intent: Intent, callback: ValueCallback<Array<Uri>>) {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        runCatching { fileUploadLauncher.launch(intent) }.onFailure {
            fileCallback = null
            callback.onReceiveValue(null)
            toast("Tidak ada aplikasi pemilih file.")
        }
    }

    override fun onRequestMediaPermissions(permissions: Array<String>, onResult: (Boolean) -> Unit) {
        val missing = permissions.filter { !granted(it) }
        if (missing.isEmpty()) {
            onResult(true)
            return
        }
        if (mediaResult != null) {
            onResult(false)
            return
        }
        mediaResult = onResult
        mediaLauncher.launch(missing.toTypedArray())
    }

    override fun onDownloadSaved(download: VaultDownload) {
        renderTabs()
        toast("Tersimpan di Download: ${download.fileName}")
    }

    private fun dp(value: Int): Int = ThemeManager.dp(this, value)

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
