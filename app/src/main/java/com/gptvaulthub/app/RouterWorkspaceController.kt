package com.gptvaulthub.app

import com.gptvaulthub.app.NeuralTopologyCanvasView.NodeStatus
import com.gptvaulthub.app.NeuralTopologyCanvasView.TopologyNodeItem
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONTokener

class RouterWorkspaceController(
    private val activity: AppCompatActivity,
    private val db: AccountDbHelper,
    sessions: SessionManager,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val container: LinearLayout,
    private val host: RouterHost
) {
    interface RouterHost {
        fun palette(): ThemeManager.Palette
        fun hasSession(account: Account): Boolean
        fun liveState(accountId: Long): AccountLiveState
        fun setLiveState(accountId: Long, state: AccountLiveState)
        fun resetFinishedStates()
        fun webContainer(): FrameLayout
        fun isRouterActive(): Boolean
        fun prepareForBatch()
        fun freezeSingleWebView()
        fun openChat(accountId: Long, url: String)
        fun pickFiles(accountId: Long?)
        fun onAccountsChanged()
    }

    var webPeek = false
        private set
    var isBatchRunning = false
        private set

    private val selectedIds = linkedSetOf<Long>()
    private var branchAuto = true
    private var autoPrompt = ""
    private val autoFiles = mutableListOf<Uri>()
    private val manualPrompts = mutableMapOf<Long, String>()
    private val manualFiles = mutableMapOf<Long, MutableList<Uri>>()
    private val monitorItems = mutableListOf<OrchestratorTaskItem>()
    private val outputs = mutableMapOf<Long, String>()
    private val chatUrls = mutableMapOf<Long, String>()
    private val pendingQueue = mutableListOf<String>()
    private val failoverTried = mutableSetOf<Long>()
    private var masterPrompt = ""
    private var statusText = "Siap"
    private var batchToken = 0
    private var unifiedRun = false
    private var cacheSignature: String? = null
    private var cachePrompt = ""
    private var bypassCacheOnce = false
    private var plannerJob: Job? = null
    private var composerDraft = ""

    private var topology: NeuralTopologyCanvasView? = null
    private var failoverHost: LinearLayout? = null
    private var cacheHost: LinearLayout? = null
    private var statusView: TextView? = null

    private val smart = SmartRouterIntelligenceManager(activity, db, scope, mainHandler)

    private val bridge = object : RouterParallelAndScrollFixManager.HostBridge {
        override fun hasSession(account: Account): Boolean = host.hasSession(account)
        override fun resolveDeviceUserAgent(account: Account): String =
            DeviceProfiles.resolve(account).userAgent
        override fun buildIdentityScript(account: Account): String =
            ChatGptDomScripts.identityScript(DeviceProfiles.resolve(account))
        override fun injectGptHooks(view: WebView) {
            view.evaluateJavascript(ChatGptDomScripts.hooksScript(), null)
        }
        override fun setAccountLiveState(accountId: Long, stateCode: Int) {
            val state = when (stateCode) {
                RouterParallelAndScrollFixManager.STATE_PROCESSING -> AccountLiveState.PROCESSING
                RouterParallelAndScrollFixManager.STATE_DONE -> AccountLiveState.DONE
                RouterParallelAndScrollFixManager.STATE_LIMITED -> AccountLiveState.LIMITED
                else -> AccountLiveState.READY
            }
            mainHandler.post {
                host.setLiveState(accountId, state)
                if (state == AccountLiveState.LIMITED) topology?.onWorkerLimited(accountId)
            }
        }
        override fun onWorkerUrlResolved(accountId: Long, url: String) {
            mainHandler.post { rememberChat(accountId, url) }
        }
        override fun onMonitorChanged() {
            mainHandler.post { renderIfVisible() }
        }
        override fun onStatusChanged(statusText: String) {
            mainHandler.post { showStatus(statusText) }
        }
        override fun onBatchFinished(successCount: Int, totalCount: Int) {
            mainHandler.post { finishBatch(successCount, totalCount) }
        }
        override fun getWebContainer(): FrameLayout = host.webContainer()
        override fun isRouterActive(): Boolean = host.isRouterActive()
        override fun isRouterWebPeek(): Boolean = webPeek
        override fun freezeSingleWebView() = host.freezeSingleWebView()
        override fun resolveDisplayName(uri: Uri): String =
            PublicDownloadManager.resolveDisplayName(activity, uri)
        override fun decodeJsString(raw: String?): String {
            if (raw == null || raw == "null") return ""
            return runCatching { JSONTokener(raw).nextValue().toString() }.getOrDefault(raw)
        }
        override fun saveBase64Download(fileName: String, mimeType: String, base64Data: String) {
            PublicDownloadManager.saveBase64(activity, db, fileName, mimeType, base64Data, "Router AI")
        }
    }

    private val parallel =
        RouterParallelAndScrollFixManager(activity, db, sessions, scope, mainHandler, bridge)

    init {
        parallel.onWorkerStreamSnippet = { accountId, snippet ->
            mainHandler.post { topology?.onWorkerStreaming(accountId, snippet) }
        }
        parallel.onWorkerFinalOutput = { accountId, output ->
            mainHandler.post { acceptOutput(accountId, output) }
        }
    }

    fun addFiles(accountId: Long?, uris: List<Uri>) {
        val target = if (accountId == null) autoFiles else manualFiles.getOrPut(accountId) { mutableListOf() }
        uris.forEach { if (it !in target) target.add(it) }
        renderIfVisible()
    }

    fun destroy() {
        batchToken++
        plannerJob?.cancel()
        parallel.cancelActiveBatch()
        parallel.onWorkerStreamSnippet = null
        parallel.onWorkerFinalOutput = null
        topology = null
    }

    private fun renderIfVisible() {
        if (host.isRouterActive()) render()
    }

    fun render() {
        parallel.captureScrollBeforeRebuild()
        container.removeAllViews()
        topology = null
        failoverHost = null
        cacheHost = null
        db.refreshExpiredLimits()
        val p = host.palette()
        val accounts = db.accounts()
        val now = System.currentTimeMillis()
        selectedIds.retainAll(accounts.map { it.id }.toSet())
        container.setBackgroundColor(p.background)
        renderControls(accounts, now)
        if (strategy() == RouterStrategies.SELECTIVE) renderSelective(accounts, now)
        else renderUnified()
        host.webContainer().visibility = if (webPeek) View.VISIBLE else View.GONE
    }

    private fun strategy(): String = db.routerStrategy().ifBlank { RouterStrategies.SELECTIVE }

    private fun isReady(account: Account, now: Long): Boolean =
        host.hasSession(account) && !account.isLimited &&
            !GptTokenMeter.snapshot(account).isLimited && account.cooldownUntil <= now

    private fun renderControls(accounts: List<Account>, now: Long) {
        val p = host.palette()
        val controls = column(8).apply { setBackgroundColor(p.surface) }

        val strategyRow = LinearLayout(activity)
        listOf(
            "🎯 Orkestrator Selektif" to RouterStrategies.SELECTIVE,
            "⚡ Smart Auto" to RouterStrategies.SMART_AUTO,
            "🌀 Muter Otomatis" to RouterStrategies.AUTO_SWARM,
            "Bergantian" to RouterStrategies.ROUND_ROBIN,
            "Kuota Longgar" to RouterStrategies.LEAST_USED,
            "⚔️ Arena" to RouterStrategies.ARENA
        ).forEach { (caption, value) ->
            val active = strategy() == value
            strategyRow.addView(
                button(caption, if (active) p.accent else p.card, if (active) p.background else p.textSecondary) {
                    db.saveRouterStrategy(value)
                    render()
                }, wrap(right = 6)
            )
        }
        controls.addView(sideScroll(strategyRow))

        val chips = LinearLayout(activity)
        accounts.forEach { account ->
            val snap = GptTokenMeter.snapshot(account)
            val live = host.liveState(account.id)
            val cooling = account.cooldownUntil > now
            val (fg, bg, state) = when {
                !host.hasSession(account) -> Triple(p.textSecondary, p.card, "Kosong")
                live == AccountLiveState.PROCESSING -> Triple(p.warning, p.warningBg, "⏳ Proses")
                live == AccountLiveState.DONE -> Triple(p.info, p.infoBg, "✓ Selesai")
                live == AccountLiveState.LIMITED || account.isLimited || snap.isLimited ->
                    Triple(p.danger, p.dangerBg, "Limit")
                cooling -> Triple(p.danger, p.dangerBg, "Jeda ${(account.cooldownUntil - now) / 1000}s")
                else -> Triple(p.success, p.successBg, "Siap")
            }
            val chip = label("${account.label}: $state (${snap.usagePercent}%)", 11f, fg, true).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = ThemeManager.cardBg(bg, fg, 10)
                setOnClickListener {
                    if (cooling) {
                        db.clearAccountCooldown(account.id)
                        render()
                    }
                }
            }
            chips.addView(chip, wrap(right = 6))
        }
        controls.addView(sideScroll(chips), full(top = 6))

        val ready = accounts.count { isReady(it, now) }
        val poolRow = row()
        poolRow.addView(label("Pool: $ready/${accounts.size} siap", 12f, p.success, true), weighted())
        val live = label(statusText, 11f, p.textSecondary)
        statusView = live
        poolRow.addView(live, wrap(right = 6))
        controls.addView(poolRow, full(top = 6))

        val actions = row()
        actions.addView(button(if (webPeek) "Tutup Web" else "Intip Web", p.card, p.accent) {
            webPeek = !webPeek
            render()
        }, wrap(right = 4))
        actions.addView(button("Clear", p.dangerBg, p.danger) {
            db.clearUnifiedMessages()
            render()
        }, wrap(right = 4))
        actions.addView(button("Panduan", p.accentSoft, p.accent) {
            QuickSwitcherAndGuideDialogs.showModeGuideDialog(activity, db) { render() }
        }, wrap(right = 4))
        if (isBatchRunning) {
            actions.addView(button("Stop", p.dangerBg, p.danger) { cancelRun() }, wrap())
        }
        controls.addView(sideScroll(actions), full(top = 4))
        container.addView(controls, full())
    }

    private fun renderSelective(accounts: List<Account>, now: Long) {
        val p = host.palette()
        val scroll = parallel.obtainAntiScrollView(activity)
        (scroll.parent as? ViewGroup)?.removeView(scroll)
        scroll.removeAllViews()
        val body = column(12)

        val canvas = NeuralTopologyCanvasView(activity)
        canvas.applyThemePalette(p)
        canvas.onOpenChatRequested = { accountId -> host.openChat(accountId, chatUrls[accountId].orEmpty()) }
        topology = canvas
        body.addView(canvas, full(bottom = 8))
        refreshTopology(accounts, now)

        val failover = column(0)
        failoverHost = failover
        body.addView(failover, full())
        val cache = column(0)
        cacheHost = cache
        body.addView(cache, full())

        body.addView(buildPool(accounts, now), full(bottom = 10))
        body.addView(buildExecution(accounts.filter { it.id in selectedIds }), full(bottom = 10))
        body.addView(buildMonitor(), full(bottom = 16))

        scroll.addView(body)
        container.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        parallel.restoreScrollAfterRebuild(scroll)
    }

    private fun buildPool(accounts: List<Account>, now: Long): View {
        val p = host.palette()
        val card = panel()
        val header = row()
        header.addView(label("1. Jumlah (N) & Pool Akun", 14f, p.textPrimary, true), weighted())
        val badge = label("N = ${selectedIds.size} / ${accounts.size}", 11f, p.accent, true)
        parallel.registerPoolHeaderBadge(badge)
        header.addView(badge, wrap())
        card.addView(header)
        card.addView(label("Akun yang tidak dicentang tidak disentuh.", 11f, p.textSecondary), full(bottom = 6))

        val stepper = row()
        stepper.addView(button("−", p.card, p.accent) {
            selectedIds.lastOrNull()?.let { selectedIds.remove(it) }
            render()
        }, wrap(right = 6))
        stepper.addView(label("${selectedIds.size} Akun", 12.5f, p.textPrimary, true), wrap(right = 6))
        stepper.addView(button("+", p.card, p.accent) {
            accounts.filter { it.id !in selectedIds }
                .sortedWith(compareBy<Account>({ !isReady(it, now) }, { it.sortOrder }))
                .firstOrNull()?.let { selectedIds.add(it.id) }
            render()
        }, wrap(right = 6))
        stepper.addView(button("Pilih Terlonggar", p.successBg, p.success) {
            val n = selectedIds.size.coerceAtLeast(1)
            val best = accounts.filter { isReady(it, now) }
                .sortedBy { GptTokenMeter.snapshot(it).usagePercent }
                .take(n)
            selectedIds.clear()
            selectedIds.addAll(best.map { it.id })
            render()
        }, wrap(right = 6))
        stepper.addView(button("Reset", p.dangerBg, p.danger) {
            selectedIds.clear()
            render()
        }, wrap())
        card.addView(sideScroll(stepper), full(bottom = 8))

        accounts.forEachIndexed { index, account ->
            val checked = account.id in selectedIds
            val snap = GptTokenMeter.snapshot(account)
            val line = row().apply {
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = ThemeManager.cardBg(
                    if (checked) p.accentSoft else p.surface,
                    if (checked) p.accent else p.border, 12, if (checked) 2 else 1
                )
            }
            parallel.registerAccountCheckCard(account.id, line, p.surface, p.accent, p.border)
            val box = CheckBox(activity).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, value ->
                    if (value) selectedIds.add(account.id) else selectedIds.remove(account.id)
                    mainHandler.post { render() }
                }
            }
            line.addView(box, wrap())
            val info = column(0)
            info.addView(label("%02d  %s".format(index + 1, account.label), 12.5f, p.textPrimary, true))
            val sub = when {
                !host.hasSession(account) -> "Belum login"
                account.isLimited || snap.isLimited -> "Limit tercapai"
                account.cooldownUntil > now -> "Cooldown ${(account.cooldownUntil - now) / 1000}s"
                else -> "Siap • ${snap.detectedModel}"
            }
            info.addView(label(sub, 10.5f, p.textSecondary))
            line.addView(info, weighted())
            val tint = if (snap.usagePercent >= 85) p.danger else if (snap.usagePercent >= 60) p.warning else p.success
            line.addView(label("${snap.windowHours}J: ${snap.usagePercent}%", 11f, tint, true), wrap())
            line.setOnClickListener { box.isChecked = !box.isChecked }
            card.addView(line, full(bottom = 5))
        }
        return card
    }

    private fun buildExecution(selected: List<Account>): View {
        val p = host.palette()
        val count = selected.size
        val card = panel()
        card.addView(label("2. Mode Eksekusi ($count Akun)", 14f, p.textPrimary, true), full(bottom = 8))
        val tabs = row()
        tabs.addView(button("🤖 Cabang A: Otomatis", if (branchAuto) p.accent else p.card, if (branchAuto) p.background else p.accent) {
            branchAuto = true
            render()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(button("✍️ Cabang B: Manual", if (!branchAuto) p.accent else p.card, if (!branchAuto) p.background else p.accent) {
            branchAuto = false
            render()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(tabs, full(bottom = 8))

        if (branchAuto) {
            val hasKey = db.setting("ai_api_key").isNotBlank()
            card.addView(label(
                if (hasKey) "AI Splitter memecah 1 proyek menjadi $count sub-tugas."
                else "API key kosong di Atur: pembagian memakai planner cadangan.",
                11f, if (hasKey) p.success else p.warning
            ), full(bottom = 6))
            val input = field(autoPrompt, "Tulis 1 prompt proyek utama…", 3) { autoPrompt = it }
            card.addView(input, full(bottom = 6))
            card.addView(button("📎 Lampirkan File Proyek (${autoFiles.size})", p.card, p.accent) {
                host.pickFiles(null)
            }, full(bottom = 4))
            addFileChips(card, autoFiles)
            val run = button("🚀 Pecah & Jalankan ke $count Akun", p.accent, p.background) { launchAuto() }
            parallel.registerAutoBranchControls(input, run)
            card.addView(run, full(top = 4))
            return card
        }

        if (selected.isEmpty()) {
            card.addView(label("Centang minimal 1 akun di pool.", 12f, p.danger))
            return card
        }
        selected.forEachIndexed { index, account ->
            val files = manualFiles.getOrPut(account.id) { mutableListOf() }
            val inner = column(10).apply { background = ThemeManager.cardBg(p.surface, p.border, 14) }
            inner.addView(label("Kartu ${index + 1}/$count • ${account.label}", 12.5f, p.accent, true), full(bottom = 6))
            inner.addView(field(manualPrompts[account.id].orEmpty(), "Perintah untuk ${account.label}…", 2) {
                manualPrompts[account.id] = it
            }, full(bottom = 6))
            inner.addView(button("📎 Pilih File (${files.size})", p.card, p.accent) {
                host.pickFiles(account.id)
            }, full(bottom = 4))
            addFileChips(inner, files)
            card.addView(inner, full(bottom = 8))
        }
        card.addView(button("🚀 Kirim Serentak ke $count Akun", p.success, p.background) { launchManual() }, full())
        return card
    }

    private fun addFileChips(parent: LinearLayout, files: MutableList<Uri>) {
        val p = host.palette()
        files.toList().forEach { uri ->
            val chip = row()
            chip.addView(label("📄 " + PublicDownloadManager.resolveDisplayName(activity, uri), 11f, p.accent), weighted())
            chip.addView(label("✕", 13f, p.danger, true).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    files.remove(uri)
                    render()
                }
            }, wrap())
            parent.addView(chip, full(bottom = 3))
        }
    }

    private fun buildMonitor(): View {
        val p = host.palette()
        val card = panel()
        val header = row()
        header.addView(label("3. Monitor Tugas Per-Akun", 14f, p.textPrimary, true), weighted())
        header.addView(button("Bersihkan", p.card, p.textSecondary) {
            if (!isBatchRunning) {
                monitorItems.clear()
                outputs.clear()
                render()
            }
        }, wrap())
        card.addView(header, full(bottom = 6))
        if (monitorItems.isEmpty()) card.addView(label("Belum ada tugas.", 11.5f, p.textSecondary))
        monitorItems.forEach { item ->
            val (state, tint) = when (item.status) {
                OrchestratorItemStatus.WAITING -> "Antre" to p.textSecondary
                OrchestratorItemStatus.PROCESSING -> "⏳ Proses" to p.warning
                OrchestratorItemStatus.DONE -> "✅ Selesai" to p.info
                OrchestratorItemStatus.ERROR -> "❌ Gagal" to p.danger
            }
            val line = row()
            val info = column(0)
            info.addView(label("${item.accountLabel} • $state", 12f, tint, true))
            val note = if (item.errorNote.isBlank()) item.taskTitle else "${item.taskTitle} — ${item.errorNote}"
            info.addView(label(note, 10.5f, p.textSecondary))
            line.addView(info, weighted())
            line.addView(button("Buka Chat ↗", p.card, p.accent) {
                host.openChat(item.accountId, chatUrls[item.accountId].orEmpty())
            }, wrap())
            card.addView(line, full(bottom = 5))
        }
        if (!isBatchRunning && outputs.isNotEmpty()) {
            card.addView(button("🧬 1-Click Synthesis Merger", p.accent, p.background) {
                smart.launchSynthesisMerger(
                    masterPrompt, monitorItems.toList(), outputs.toMap(), db.setting("ai_api_key")
                ) { merged ->
                    db.addUnifiedMessage("assistant", merged, "Synthesis")
                    db.saveRouterStrategy(RouterStrategies.SMART_AUTO)
                    composerDraft = merged
                    render()
                }
            }, full(top = 6))
        }
        return card
    }

    private fun renderUnified() {
        val p = host.palette()
        val scroll = ScrollView(activity)
        val list = column(12)
        val messages = db.unifiedMessages()
        if (messages.isEmpty()) list.addView(label("Belum ada percakapan router.", 12f, p.textSecondary))
        messages.forEach { message ->
            val mine = message.role == "user"
            val bubble = label(
                "${if (mine) "Kamu" else message.routedAccount}\n${message.content}", 12.5f, p.textPrimary
            ).apply {
                setTextIsSelectable(true)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = ThemeManager.cardBg(if (mine) p.accentSoft else p.card, p.border, 14)
            }
            list.addView(bubble, full(bottom = 6))
        }
        scroll.addView(list)
        container.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

        val composer = row().apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(p.surface)
        }
        val hintText = if (strategy() == RouterStrategies.AUTO_SWARM) "Pisahkan banyak tugas dengan ---" else "Tulis prompt…"
        val input = field(composerDraft, hintText, 1) { composerDraft = it }
        composer.addView(input, weighted())
        composer.addView(button("Kirim", p.accent, p.background) { launchUnified() }, wrap())
        container.addView(composer, full())
    }

    private fun approve(source: String, target: String, preview: String, onApprove: () -> Unit) {
        VaultHumanGuard.requestApproval(activity, host.palette(), source, target, preview, onApprove) {
            showStatus("Dibatalkan (0 token)")
        }
    }

    private fun validSelection(): List<Account>? {
        if (isBatchRunning) return fail("Masih ada tugas berjalan.")
        db.refreshExpiredLimits()
        val chosen = db.accounts().filter { it.id in selectedIds }
        if (chosen.isEmpty()) return fail("Pilih minimal 1 akun.")
        val now = System.currentTimeMillis()
        val blocked = chosen.filter { !isReady(it, now) }
        if (blocked.isNotEmpty()) return fail("Belum siap: " + blocked.joinToString { it.label })
        return chosen
    }

    private fun fail(message: String): List<Account>? {
        toast(message)
        return null
    }

    private fun launchAuto() {
        val accounts = validSelection() ?: return
        val files = autoFiles.toList()
        if (autoPrompt.isBlank() && files.isEmpty()) {
            toast("Isi prompt proyek atau lampirkan file.")
            return
        }
        val prompt = autoPrompt.trim().ifBlank { "Analisis dan kerjakan seluruh file lampiran secara lengkap." }
        val signature = smart.computeAttachmentSignature(files)
        if (!bypassCacheOnce) {
            val cached = smart.lookupSemanticCache(prompt, signature)
            if (cached != null && cached.outputs.size == accounts.size) {
                showCacheBanner(cached)
                return
            }
        }
        bypassCacheOnce = false
        val names = accounts.joinToString { it.label }
        approve("Orkestrator Selektif (Otomatis)", "${accounts.size} akun ($names) • ${files.size} file", prompt) {
            val token = beginRun(false)
            showStatus("Membagi proyek ke ${accounts.size} sub-tugas…")
            render()
            val fileNames = files.joinToString { PublicDownloadManager.resolveDisplayName(activity, it) }
            plannerJob = scope.launch {
                val planned = runCatching {
                    AiOrchestratorClient().planSwarmTasks(
                        apiKey = db.setting("ai_api_key"),
                        preferredModel = db.setting("ai_model"),
                        rawPrompt = prompt,
                        accountCount = accounts.size,
                        baseUrl = db.setting("ai_base_url"),
                        backupModel = db.setting("ai_backup_model"),
                        attachmentContext = fileNames
                    )
                }
                if (token != batchToken) return@launch
                val result = planned.getOrNull()
                if (result == null) {
                    isBatchRunning = false
                    showStatus("Planner gagal: ${planned.exceptionOrNull()?.message.orEmpty()}")
                    renderIfVisible()
                    return@launch
                }
                val (subTasks, tag) = result
                val items = accounts.mapIndexed { index, account ->
                    val sub = subTasks.getOrNull(index)
                        ?: SwarmSubTask("Bagian ${index + 1}/${accounts.size}", prompt)
                    OrchestratorTaskItem(
                        accountId = account.id,
                        accountLabel = account.label,
                        taskTitle = "${sub.title} ($tag)",
                        promptText = "[PROYEK UTAMA]\n$prompt\n\n[SUB-TUGAS ${index + 1}/${accounts.size}: ${sub.title}]\n${sub.instruction}",
                        attachedUris = files
                    )
                }
                masterPrompt = prompt
                cachePrompt = prompt
                cacheSignature = signature
                dispatch(items, token)
            }
        }
    }

    private fun launchManual() {
        val accounts = validSelection() ?: return
        val missing = accounts.filter {
            manualPrompts[it.id].isNullOrBlank() && manualFiles[it.id].isNullOrEmpty()
        }
        if (missing.isNotEmpty()) {
            toast("Isi kartu: " + missing.joinToString { it.label })
            return
        }
        val items = accounts.map { account ->
            val prompt = manualPrompts[account.id].orEmpty().trim()
            OrchestratorTaskItem(
                accountId = account.id,
                accountLabel = account.label,
                taskTitle = prompt.lineSequence().first().take(56).ifBlank { "Tugas lampiran" },
                promptText = prompt,
                attachedUris = manualFiles[account.id]?.toList().orEmpty()
            )
        }
        val preview = items.joinToString(" | ") { "[${it.accountLabel}] ${it.taskTitle}" }
        val files = items.sumOf { it.attachedUris.size }
        approve("Orkestrator Selektif (Manual)", "${items.size} akun • $files file", preview) {
            val token = beginRun(false)
            masterPrompt = preview
            dispatch(items, token)
        }
    }

    private fun launchUnified() {
        if (isBatchRunning) {
            toast("Masih ada tugas berjalan.")
            return
        }
        val draft = composerDraft.trim()
        if (draft.isEmpty()) return
        db.refreshExpiredLimits()
        val now = System.currentTimeMillis()
        val ready = db.accounts().filter { isReady(it, now) }
        if (ready.isEmpty()) {
            toast("Tidak ada akun yang siap.")
            return
        }
        val mode = strategy()
        val prompts = if (mode == RouterStrategies.AUTO_SWARM) {
            draft.split("---").map { it.trim() }.filter { it.isNotEmpty() }
        } else listOf(draft)
        if (prompts.isEmpty()) return
        val targets = when (mode) {
            RouterStrategies.ARENA -> ready.sortedBy { GptTokenMeter.snapshot(it).usagePercent }.take(3)
            RouterStrategies.ROUND_ROBIN -> {
                val index = db.routerRrIndex().coerceAtLeast(0) % ready.size
                listOf(ready[index])
            }
            RouterStrategies.LEAST_USED -> listOf(ready.minByOrNull { GptTokenMeter.snapshot(it).usagePercent } ?: ready.first())
            RouterStrategies.AUTO_SWARM -> ready.take(prompts.size)
            else -> listOf(ready.sortedWith(
                compareByDescending<Account> { it.healthScore }.thenBy { GptTokenMeter.snapshot(it).usagePercent }
            ).first())
        }
        approve("Router AI", targets.joinToString { it.label }, draft.take(400)) {
            if (mode == RouterStrategies.ROUND_ROBIN) db.saveRouterRrIndex(db.routerRrIndex() + 1)
            composerDraft = ""
            db.addUnifiedMessage("user", draft, "Kamu")
            val token = beginRun(true)
            masterPrompt = draft
            if (mode == RouterStrategies.AUTO_SWARM) pendingQueue.addAll(prompts.drop(targets.size))
            val items = targets.mapIndexed { index, account ->
                val prompt = if (mode == RouterStrategies.AUTO_SWARM) prompts[index] else draft
                OrchestratorTaskItem(account.id, account.label, prompt.take(56), prompt, emptyList())
            }
            dispatch(items, token)
        }
    }

    private fun beginRun(unified: Boolean): Int {
        unifiedRun = unified
        isBatchRunning = true
        cacheSignature = null
        pendingQueue.clear()
        failoverTried.clear()
        outputs.clear()
        monitorItems.clear()
        return ++batchToken
    }

    private fun dispatch(items: List<OrchestratorTaskItem>, token: Int) {
        if (token != batchToken || items.isEmpty()) return
        isBatchRunning = true
        host.resetFinishedStates()
        host.prepareForBatch()
        items.forEach { item ->
            chatUrls.remove(item.accountId)
            outputs.remove(item.accountId)
            db.incrementPrompt(item.accountId)
            db.account(item.accountId)?.let {
                QuotaResetReceiver.schedule(activity, it.id, it.label, it.resetTs)
            }
            val index = monitorItems.indexOfFirst { it.accountId == item.accountId }
            if (index >= 0) monitorItems[index] = item else monitorItems.add(item)
        }
        render()
        topology?.onDispatchStarted(items.map { it.accountId })
        parallel.executeBatchInParallel(
            batchToken = token,
            isBatchTokenValid = { token == batchToken },
            items = items
        )
    }

    private fun acceptOutput(accountId: Long, output: String) {
        if (!isBatchRunning) return
        val item = monitorItems.firstOrNull { it.accountId == accountId } ?: return
        outputs[accountId] = output
        topology?.onWorkerCompleted(accountId, item.latencyMs, output.take(120))
        rememberChat(accountId, chatUrls[accountId].orEmpty())
        if (unifiedRun) {
            db.addUnifiedMessage("assistant", output, item.accountLabel)
            renderIfVisible()
        }
    }

    private fun rememberChat(accountId: Long, url: String) {
        if (url.isNotBlank()) chatUrls[accountId] = url
        val item = monitorItems.firstOrNull { it.accountId == accountId } ?: return
        val saved = chatUrls[accountId].orEmpty()
        if (saved.isNotBlank() && outputs.containsKey(accountId)) {
            db.saveConversation(accountId, item.accountLabel, item.taskTitle, outputs[accountId].orEmpty().take(240), saved)
        }
    }

    private fun finishBatch(successCount: Int, totalCount: Int) {
        if (!isBatchRunning) return
        isBatchRunning = false
        monitorItems.forEach {
            if (it.status == OrchestratorItemStatus.ERROR) db.recordRouteFailure(it.accountId)
        }
        showStatus("Selesai $successCount/$totalCount")
        host.onAccountsChanged()

        if (unifiedRun) {
            monitorItems.filter { it.status == OrchestratorItemStatus.ERROR }.forEach {
                db.addUnifiedMessage("assistant", "Gagal: ${it.errorNote}", it.accountLabel)
            }
            if (pendingQueue.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val ready = db.accounts().filter { isReady(it, now) }
                if (ready.isEmpty()) {
                    composerDraft = pendingQueue.joinToString("\n---\n")
                    pendingQueue.clear()
                } else {
                    val wave = ready.take(pendingQueue.size).map { account ->
                        val prompt = pendingQueue.removeAt(0)
                        OrchestratorTaskItem(account.id, account.label, prompt.take(56), prompt, emptyList())
                    }
                    monitorItems.clear()
                    dispatch(wave, batchToken)
                    return
                }
            }
            renderIfVisible()
            return
        }

        val signature = cacheSignature
        if (signature != null && monitorItems.isNotEmpty() && monitorItems.all { outputs.containsKey(it.accountId) }) {
            smart.saveToSemanticCache(cachePrompt, signature, monitorItems.map { outputs[it.accountId].orEmpty() })
        }
        renderIfVisible()
        offerFailover()
    }

    private fun offerFailover() {
        val banner = failoverHost ?: return
        val broken = monitorItems.firstOrNull {
            it.status == OrchestratorItemStatus.ERROR && it.accountId !in failoverTried
        } ?: return
        val busyIds = monitorItems.map { it.accountId }.toSet()
        val candidate = smart.findFailoverCandidate(broken.accountId, db.accounts(), busyIds, broken) ?: return
        failoverTried.add(broken.accountId)
        smart.showFailoverConfirmationBanner(banner, candidate, { approved ->
            if (!isBatchRunning) {
                val backup = approved.backupAccount
                val replacement = approved.taskItem.copy(
                    accountId = backup.id,
                    accountLabel = backup.label,
                    status = OrchestratorItemStatus.WAITING,
                    latencyMs = 0L,
                    errorNote = ""
                )
                val index = monitorItems.indexOfFirst { it.accountId == approved.failedAccountId }
                if (index >= 0) monitorItems[index] = replacement
                val backupSnap = GptTokenMeter.snapshot(backup)
                topology?.onNodeRerouted(
                    approved.failedAccountId,
                    TopologyNodeItem(
                        accountId = backup.id,
                        label = backup.label,
                        modelTag = backupSnap.detectedModel,
                        quotaRemainingPct = (100 - backupSnap.usagePercent).coerceIn(0, 100),
                        status = NodeStatus.DISPATCHING,
                        latencyMs = backup.lastLatencyMs,
                        previewText = outputs[backup.id].orEmpty().take(120)
                    )
                )
                dispatch(listOf(replacement), ++batchToken)
            }
        }, { offerFailover() })
    }

    private fun showCacheBanner(entry: CachedBatchEntry) {
        val banner = cacheHost ?: return
        val p = host.palette()
        banner.removeAllViews()
        val card = panel()
        card.addView(label("⚡ Prompt dan lampiran yang sama sudah pernah dijalankan.", 12f, p.info, true))
        val actions = row()
        actions.addView(button("Pakai Hasil Cache", p.infoBg, p.info) {
            AlertDialog.Builder(activity)
                .setTitle("Hasil Cache")
                .setMessage(entry.outputs.joinToString("\n\n———\n\n"))
                .setPositiveButton("Tutup", null)
                .show()
        }, wrap(right = 6))
        actions.addView(button("Jalankan Ulang", p.card, p.accent) {
            bypassCacheOnce = true
            banner.removeAllViews()
            launchAuto()
        }, wrap())
        card.addView(actions)
        banner.addView(card, full(bottom = 8))
    }

    private fun cancelRun() {
        batchToken++
        plannerJob?.cancel()
        parallel.cancelActiveBatch()
        isBatchRunning = false
        pendingQueue.clear()
        monitorItems.filter {
            it.status == OrchestratorItemStatus.WAITING || it.status == OrchestratorItemStatus.PROCESSING
        }.forEach {
            it.status = OrchestratorItemStatus.ERROR
            it.errorNote = "Dihentikan"
            host.setLiveState(it.accountId, AccountLiveState.READY)
        }
        showStatus("Dihentikan")
        render()
    }

    private fun refreshTopology(accounts: List<Account>, now: Long) {
        val view = topology ?: return
        val nodes = accounts.filter { selectedIds.isEmpty() || it.id in selectedIds }.map { account ->
            val snap = GptTokenMeter.snapshot(account)
            val item = monitorItems.firstOrNull { it.accountId == account.id }
            val status = when {
                account.isLimited || snap.isLimited -> NodeStatus.LIMITED
                item?.status == OrchestratorItemStatus.PROCESSING -> NodeStatus.STREAMING
                item?.status == OrchestratorItemStatus.DONE -> NodeStatus.DONE
                else -> NodeStatus.READY
            }
            TopologyNodeItem(
                account.id, account.label, snap.detectedModel,
                (100 - snap.usagePercent).coerceIn(0, 100), status,
                account.lastLatencyMs, outputs[account.id].orEmpty().take(120)
            )
        }
        view.updateNodes(nodes)
        val capacity = if (nodes.isEmpty()) 0 else nodes.sumOf { it.quotaRemainingPct } / nodes.size
        val latencies = accounts.map { it.lastLatencyMs }.filter { it > 0L }
        val average = if (latencies.isEmpty()) 0L else latencies.sum() / latencies.size
        val nextReset = accounts.map { it.resetTs }.filter { it > now }.minOrNull() ?: 0L
        view.updateTelemetryHud(capacity, average, nextReset)
    }

    private fun showStatus(value: String) {
        statusText = value
        statusView?.text = value
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = ThemeManager.dp(activity, value)

    private fun column(padding: Int) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun panel() = column(12).apply {
        val p = host.palette()
        background = ThemeManager.cardBg(p.card, p.border, 16)
    }

    private fun sideScroll(child: View) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(child)
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(caption: String, fill: Int, textColor: Int, onClick: () -> Unit) =
        Button(activity).apply {
            text = caption
            textSize = 11.5f
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            ThemeManager.stylePill(this, fill, textColor, host.palette().border)
            setOnClickListener { onClick() }
        }

    private fun field(value: String, hintText: String, lines: Int, onChange: (String) -> Unit) =
        EditText(activity).apply {
            val p = host.palette()
            setText(value)
            hint = hintText
            minLines = lines
            maxLines = 7
            textSize = 13f
            setTextColor(p.textPrimary)
            setHintTextColor(p.textSecondary)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = ThemeManager.cardBg(p.surface, p.border, 12)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    onChange(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }

    private fun full(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(top), 0, dp(bottom)) }

    private fun wrap(right: Int = 0) =
        LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(right), 0) }

    private fun weighted() =
        LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(6), 0) }
}
