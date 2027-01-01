package com.gptvaulthub.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class RouterParallelAndScrollFixManager(
    private val activity: AppCompatActivity,
    private val db: AccountDbHelper,
    private val sessions: SessionManager,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val host: HostBridge
) {
    interface HostBridge {
        fun hasSession(account: Account): Boolean
        fun resolveDeviceUserAgent(account: Account): String
        fun buildIdentityScript(account: Account): String
        fun injectGptHooks(view: WebView)
        fun setAccountLiveState(accountId: Long, stateCode: Int)
        fun onWorkerUrlResolved(accountId: Long, url: String)
        fun onMonitorChanged()
        fun onStatusChanged(statusText: String)
        fun onBatchFinished(successCount: Int, totalCount: Int)
        fun getWebContainer(): FrameLayout
        fun isRouterActive(): Boolean
        fun isRouterWebPeek(): Boolean
        fun freezeSingleWebView()
        fun resolveDisplayName(uri: Uri): String
        fun decodeJsString(raw: String?): String
        fun saveBase64Download(fileName: String, mimeType: String, base64Data: String)
    }

    companion object {
        const val STATE_READY = 0
        const val STATE_PROCESSING = 1
        const val STATE_DONE = 2
        const val STATE_LIMITED = 3

        private const val MAX_FILE_BYTES = 12 * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 20 * 1024 * 1024
        private const val HARD_TIMEOUT_MS = 8 * 60_000L
        private const val IDLE_TIMEOUT_MS = 120_000L
    }

    var onWorkerStreamSnippet: ((Long, String) -> Unit)? = null
    var onWorkerFinalOutput: ((Long, String) -> Unit)? = null

    private var savedScrollY = 0
    private var restoring = false
    private var activeScroll: AntiJumpScrollView? = null
    private var badgeRef: TextView? = null
    private var inputRef: EditText? = null
    private var runRef: Button? = null
    private val cards = HashMap<Long, CardHolder>()

    private data class CardHolder(val card: LinearLayout, val bg: Int, val active: Int, val stroke: Int)

    fun registerPoolHeaderBadge(badge: TextView) {
        badgeRef = badge
    }

    fun registerAutoBranchControls(input: EditText, runBtn: Button) {
        inputRef = input
        runRef = runBtn
    }

    fun registerAccountCheckCard(accountId: Long, card: LinearLayout, defaultBg: Int, activeStroke: Int, defaultStroke: Int) {
        cards[accountId] = CardHolder(card, defaultBg, activeStroke, defaultStroke)
    }

    fun updateAccountCardInPlace(accountId: Long, isChecked: Boolean, selectedCount: Int, totalAccounts: Int) {
        cards[accountId]?.let { h ->
            h.card.background = GradientDrawable().apply {
                setColor(if (isChecked) ColorUtils.blendARGB(h.bg, h.active, 0.10f) else h.bg)
                setStroke(ThemeManager.dp(activity, if (isChecked) 2 else 1), if (isChecked) h.active else h.stroke)
                cornerRadius = ThemeManager.dp(activity, 12).toFloat()
            }
            findCheckBox(h.card)?.let { if (it.isChecked != isChecked) it.isChecked = isChecked }
        }
        badgeRef?.text = "N = $selectedCount / $totalAccounts Akun"
        inputRef?.hint = "Tulis 1 prompt proyek utama. AI akan memecahnya menjadi $selectedCount sub-tugas untuk $selectedCount akun terpilih..."
        runRef?.text = "🚀 Pecah & Jalankan ke $selectedCount Akun Terpilih"
    }

    private fun findCheckBox(group: ViewGroup): CheckBox? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is CheckBox) return child
            if (child is ViewGroup) findCheckBox(child)?.let { return it }
        }
        return null
    }

    fun captureScrollBeforeRebuild() {
        activeScroll?.let { if (it.isAttachedToWindow) savedScrollY = it.scrollY.coerceAtLeast(0) }
    }

    fun obtainAntiScrollView(context: Context): ScrollView {
        cards.clear()
        badgeRef = null
        inputRef = null
        runRef = null
        return AntiJumpScrollView(context).also {
            it.isFillViewport = true
            activeScroll = it
        }
    }

    fun restoreScrollAfterRebuild(scrollView: ScrollView) {
        val target = savedScrollY
        restoring = true
        scrollView.post { scrollView.scrollTo(0, target) }
        scrollView.postDelayed({
            scrollView.scrollTo(0, target)
            restoring = false
        }, 80L)
    }

    private inner class AntiJumpScrollView(context: Context) : ScrollView(context) {
        private var touchedInput = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                touchedInput = hitsEditText(this, ev.rawX.toInt(), ev.rawY.toInt())
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int =
            if (touchedInput && !restoring) super.computeScrollDeltaToGetChildRectOnScreen(rect) else 0

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (!restoring && this === activeScroll) savedScrollY = t.coerceAtLeast(0)
        }

        private fun hitsEditText(view: View, x: Int, y: Int): Boolean {
            if (view.visibility != View.VISIBLE) return false
            if (view is EditText) {
                val r = Rect()
                return view.getGlobalVisibleRect(r) && r.contains(x, y)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) if (hitsEditText(view.getChildAt(i), x, y)) return true
            }
            return false
        }
    }

    private class Worker(val item: OrchestratorTaskItem) {
        @Volatile var limited = false
        @Volatile var crashed = false
        @Volatile var active = true
        var view: WebView? = null
    }

    private class Batch(val total: Int) {
        var done = 0
        var success = 0
        var previousVisibility: Int? = null
        val jobs = ArrayList<Job>()
        val workers = ArrayList<Worker>()
    }

    private var batch: Batch? = null

    fun cancelActiveBatch() {
        val current = batch ?: return
        batch = null
        current.jobs.forEach { it.cancel() }
        current.workers.forEach { w ->
            val status = w.item.status
            if (status == OrchestratorItemStatus.WAITING || status == OrchestratorItemStatus.PROCESSING) {
                w.item.status = OrchestratorItemStatus.ERROR
                w.item.errorNote = "Dibatalkan"
                host.setAccountLiveState(w.item.accountId, STATE_READY)
            }
            destroy(w)
        }
        restoreContainer(current)
        host.onMonitorChanged()
    }

    fun executeBatchInParallel(batchToken: Int, isBatchTokenValid: () -> Boolean, items: List<OrchestratorTaskItem>) {
        if (items.isEmpty()) return
        cancelActiveBatch()
        host.freezeSingleWebView()

        val current = Batch(items.size)
        batch = current
        val isolated = supportsProfiles()
        val limit = if (isolated) concurrencyLimit() else 1
        val gate = Semaphore(limit)
        val valid = { batch === current && isBatchTokenValid() }

        items.forEach { item ->
            item.status = OrchestratorItemStatus.WAITING
            item.errorNote = "Antre..."
            item.latencyMs = 0L
            current.workers.add(Worker(item))
        }
        host.onStatusChanged(
            if (isolated) "⚡ Batch #$batchToken: ${items.size} akun, maksimal $limit paralel"
            else "⚠️ WebView HP ini belum mendukung multi-profil: ${items.size} akun dijalankan bergantian"
        )
        host.onMonitorChanged()

        current.workers.forEach { worker ->
            val job = scope.launch(Dispatchers.Main, start = CoroutineStart.LAZY) {
                gate.withPermit {
                    if (!valid()) return@withPermit
                    val ok = try {
                        runWorker(current, worker, valid)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        fail(worker, "Error: ${e.javaClass.simpleName}")
                    } finally {
                        destroy(worker)
                    }
                    if (!valid()) return@withPermit
                    current.done++
                    if (ok) current.success++
                    host.onMonitorChanged()
                    if (current.done < current.total) {
                        host.onStatusChanged("⚡ Paralel: ${current.done}/${current.total} selesai...")
                    } else {
                        restoreContainer(current)
                        val failed = current.total - current.success
                        host.onStatusChanged(
                            if (failed == 0) "✅ Selesai (${current.success}/${current.total} akun)"
                            else "✅ Selesai (${current.success} sukses, $failed limit/gagal)"
                        )
                        host.onBatchFinished(current.success, current.total)
                    }
                }
            }
            current.jobs.add(job)
        }
        current.jobs.toList().forEach { it.start() }
    }

    private fun concurrencyLimit(): Int {
        val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val gb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
        return when {
            manager.isLowRamDevice || gb < 3.0 -> 2
            gb < 6.0 -> 4
            else -> 6
        }
    }

    private suspend fun runWorker(current: Batch, worker: Worker, valid: () -> Boolean): Boolean {
        val item = worker.item
        val account = db.account(item.accountId) ?: return fail(worker, "Akun tidak ditemukan")
        if (!host.hasSession(account)) return fail(worker, "Belum login")
        if (account.isLimited || account.cooldownUntil > System.currentTimeMillis()) {
            item.status = OrchestratorItemStatus.ERROR
            item.errorNote = "Limit / cooldown"
            host.setAccountLiveState(account.id, STATE_LIMITED)
            return false
        }
        if (item.promptText.isBlank() && item.attachedUris.isEmpty()) return fail(worker, "Prompt dan file kosong")

        item.status = OrchestratorItemStatus.PROCESSING
        note(worker, "Menyiapkan WebView...")
        host.setAccountLiveState(account.id, STATE_PROCESSING)

        val payload = readFiles(item.attachedUris) ?: return fail(worker, "File gagal dibaca / lebih dari 12 MB (total 20 MB)")

        val view = WebView(activity)
        worker.view = view
        val cookies = bindProfile(view, account.id) ?: CookieManager.getInstance()
        configure(view, account, worker, cookies, valid)

        val container = host.getWebContainer()
        if (current.previousVisibility == null) current.previousVisibility = container.visibility
        container.visibility = if (host.isRouterActive() && !host.isRouterWebPeek()) View.INVISIBLE else View.VISIBLE
        container.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.onResume()
        view.resumeTimers()

        hydrateCookies(cookies, account.cookiesJson)
        view.loadUrl(ChatGptDomScripts.NEW_CHAT_URL)

        var ready = "WAIT"
        val readyDeadline = System.currentTimeMillis() + 30_000L
        while (valid() && !worker.crashed && System.currentTimeMillis() < readyDeadline) {
            delay(500L)
            ready = if (worker.limited) "RATE_LIMITED" else eval(view, ChatGptDomScripts.probeEditorReadyJs())
            if (ready == "RATE_LIMITED" || ready == "LOGIN_REQUIRED") break
            if (ready == "READY") {
                delay(1200L)
                ready = eval(view, ChatGptDomScripts.probeEditorReadyJs())
                if (ready == "READY" || ready == "LOGIN_REQUIRED") break
            }
        }
        if (!valid()) return false
        when {
            ready == "RATE_LIMITED" -> return limited(worker)
            ready == "LOGIN_REQUIRED" -> return fail(worker, "Sesi habis / login ulang")
            ready != "READY" -> return fail(worker, "Halaman lambat / cek login", 3)
        }

        if (payload.first.length() > 0) {
            note(worker, "Mengunggah ${payload.first.length()} file...")
            val method = eval(view, ChatGptDomScripts.universalFileUploadJs(payload.first))
            if (method != "input" && method != "drop") return fail(worker, "Upload tidak didukung halaman")
            var attached = false
            for (attempt in 0 until 120) {
                delay(500L)
                if (!valid()) return false
                if (eval(view, ChatGptDomScripts.verifyAttachmentChipJs(payload.second)) == "ATTACHED_READY") {
                    attached = true
                    break
                }
            }
            if (!attached) return fail(worker, "Upload file belum terkonfirmasi")
        }

        note(worker, "Mengirim...")
        if (item.promptText.isNotEmpty() && eval(view, ChatGptDomScripts.injectPromptJs(item.promptText)) != "true") {
            return fail(worker, "Editor menolak prompt")
        }
        var sent = false
        for (attempt in 0 until 12) {
            delay(600L)
            if (!valid()) return false
            val result = eval(view, ChatGptDomScripts.clickSendJs(attempt >= 6))
            if (result == "sent") {
                sent = true
                break
            }
            if (result == "enter") {
                delay(1000L)
                sent = eval(view, ChatGptDomScripts.checkStreamingJs()) == "true" || view.url.orEmpty().contains("/c/")
                if (sent) break
            }
        }
        if (!sent) return fail(worker, "Tombol kirim tidak ditemukan")

        db.incrementPrompt(account.id)
        db.account(account.id)?.let { QuotaResetReceiver.schedule(activity, it.id, it.label, it.resetTs) }
        return awaitAnswer(worker, view, valid)
    }

    private suspend fun awaitAnswer(worker: Worker, view: WebView, valid: () -> Boolean): Boolean {
        val id = worker.item.accountId
        val startedAt = System.currentTimeMillis()
        var changedAt = startedAt
        var text = ""
        var url = ""
        note(worker, "Menunggu respons...")

        while (valid()) {
            delay(1000L)
            if (worker.crashed) return fail(worker, "WebView crash (RAM penuh)", 3)

            val latest = lastAssistant(eval(view, ChatGptDomScripts.extractConversationJs()))
            val streaming = eval(view, ChatGptDomScripts.checkStreamingJs()) == "true"
            val now = System.currentTimeMillis()

            val currentUrl = view.url.orEmpty()
            if (currentUrl != url && currentUrl.startsWith(ChatGptDomScripts.BASE_URL + "/c/")) {
                url = currentUrl
                host.onWorkerUrlResolved(id, url)
            }
            if (latest.isNotEmpty() && latest != text) {
                text = latest
                changedAt = now
                onWorkerStreamSnippet?.invoke(id, text.takeLast(240))
                note(worker, "Menerima respons (${text.length} karakter)...")
            }
            if (worker.limited && (text.isEmpty() || !streaming)) return limited(worker)

            val stable = text.isNotEmpty() && !streaming && now - changedAt >= 4000L
            val idle = text.isEmpty() && !streaming && now - startedAt >= IDLE_TIMEOUT_MS
            val expired = now - startedAt >= HARD_TIMEOUT_MS

            if (stable || (expired && text.isNotEmpty())) {
                val latency = now - startedAt
                recordReply(id, view)
                db.recordRouteSuccess(id, latency)
                worker.item.latencyMs = latency
                worker.item.status = OrchestratorItemStatus.DONE
                worker.item.errorNote = if (stable) "Selesai (100%)" else "Selesai sebagian (timeout)"
                host.setAccountLiveState(id, STATE_DONE)
                onWorkerFinalOutput?.invoke(id, text)
                return true
            }
            if (idle || expired) return fail(worker, "Timeout", 3)
        }
        return false
    }

    private fun lastAssistant(json: String): String = runCatching {
        val array = JSONArray(json)
        if (array.length() == 0) "" else array.getJSONObject(array.length() - 1).optString("text").trim()
    }.getOrDefault("")

    private suspend fun recordReply(accountId: Long, view: WebView) {
        val account = db.account(accountId) ?: return
        val raw = eval(view, "(function(){return window.getGptTelemetryJson?window.getGptTelemetryJson():'{}';})();")
        val t = GptTokenMeter.parseTelemetryJson(raw, account.detectedModel, account.detectedEffort)
        val cost = GptTokenMeter.computeWeightedTurnCost(
            0, 0, (t.lastAssistantTokens - 320).coerceAtLeast(0), t.modelName, t.effortLevel, t.thinkingSeconds
        )
        db.recordTokenUsage(accountId, cost, t.modelName, t.effortLevel, t.threadContextTokens)
    }

    private fun note(worker: Worker, text: String) {
        worker.item.errorNote = text
        host.onMonitorChanged()
    }

    private fun fail(worker: Worker, reason: String, cooldownMinutes: Int = 0): Boolean {
        worker.item.status = OrchestratorItemStatus.ERROR
        worker.item.errorNote = reason
        if (cooldownMinutes > 0) {
            db.recordRouteFailure(worker.item.accountId, cooldownMinutes = cooldownMinutes, scorePenalty = 12)
        }
        host.setAccountLiveState(worker.item.accountId, STATE_READY)
        host.onMonitorChanged()
        return false
    }

    private fun limited(worker: Worker): Boolean {
        val id = worker.item.accountId
        db.setLimited(id, true)
        db.recordRouteFailure(id, cooldownMinutes = 30, scorePenalty = 25)
        worker.item.status = OrchestratorItemStatus.ERROR
        worker.item.errorNote = "Limit 100%"
        host.setAccountLiveState(id, STATE_LIMITED)
        host.onMonitorChanged()
        return false
    }

    private fun supportsProfiles(): Boolean = runCatching { isFeature("MULTI_PROFILE") }.getOrDefault(false)

    @SuppressLint("WrongConstant")
    private fun isFeature(name: String): Boolean = WebViewFeature.isFeatureSupported(name)

    private fun bindProfile(view: WebView, accountId: Long): CookieManager? {
        if (!supportsProfiles()) return null
        return try {
            val name = "vault_worker_$accountId"
            val storeClass = Class.forName("androidx.webkit.ProfileStore")
            val store = storeClass.getMethod("getInstance").invoke(null)
            val profile = storeClass.getMethod("getOrCreateProfile", String::class.java).invoke(store, name)
            WebViewCompat::class.java.getMethod("setProfile", WebView::class.java, String::class.java)
                .invoke(null, view, name)
            Class.forName("androidx.webkit.Profile").getMethod("getCookieManager").invoke(profile) as CookieManager
        } catch (e: Exception) {
            throw IllegalStateException("Profil WebView gagal dibuat", e)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(view: WebView, account: Account, worker: Worker, cookies: CookieManager, valid: () -> Boolean) {
        val identity = host.buildIdentityScript(account)
        val storage = ChatGptDomScripts.storageRestoreScript(account.localStorageJson)

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowContentAccess = true
            allowFileAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = host.resolveDeviceUserAgent(account)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(view.settings, emptySet())
        }
        val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStart) {
            if (identity.isNotBlank()) {
                WebViewCompat.addDocumentStartJavaScript(view, identity, setOf(ChatGptDomScripts.BASE_URL))
            }
            if (storage.isNotEmpty()) {
                WebViewCompat.addDocumentStartJavaScript(view, storage, setOf(ChatGptDomScripts.BASE_URL))
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(view, true)
        view.addJavascriptInterface(WorkerBridge(account.id, account.label, worker), "VaultBridge")
        view.setDownloadListener { _, _, _, _, _ -> }

        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                return true
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString() ?: return false
                return target.startsWith("blob:") || target.startsWith("data:")
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!worker.active || !valid()) return
                if (!documentStart && url.startsWith(ChatGptDomScripts.BASE_URL)) {
                    view.evaluateJavascript(identity, null)
                    view.evaluateJavascript(storage, null)
                }
                host.injectGptHooks(view)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                worker.crashed = true
                return true
            }
        }
    }

    private inner class WorkerBridge(
        private val accountId: Long,
        private val label: String,
        private val worker: Worker
    ) {
        @JavascriptInterface
        fun captureStorage(value: String) {
            if (!worker.active || !value.startsWith("{") || value == "{}") return
            db.account(accountId)?.let { db.saveSession(accountId, it.cookiesJson, value) }
        }

        @JavascriptInterface
        fun detectedEmail(email: String) {
            val clean = email.trim()
            if (worker.active && clean.contains("@") && !clean.endsWith("example.com")) {
                db.saveDetectedEmail(accountId, clean)
            }
        }

        @JavascriptInterface
        fun confirmLogout() {}

        @JavascriptInterface
        fun promptSubmitted(promptText: String, telemetryJson: String) {
            val account = db.account(accountId) ?: return
            val t = GptTokenMeter.parseTelemetryJson(telemetryJson, account.detectedModel, account.detectedEffort)
            val prompt = GptTokenMeter.estimateBpeTokens(promptText)
            val cost = GptTokenMeter.computeWeightedTurnCost(
                prompt, t.threadContextTokens, (prompt * 1.4).toInt().coerceIn(220, 1400),
                t.modelName, t.effortLevel, t.thinkingSeconds
            )
            db.recordTokenUsage(accountId, cost, t.modelName, t.effortLevel, t.threadContextTokens + prompt)
        }

        @JavascriptInterface
        fun rateLimited() {
            rateLimited("")
        }

        @JavascriptInterface
        fun rateLimited(pageTextSample: String) {
            if (!worker.active) return
            worker.limited = true
            val account = db.account(accountId) ?: return
            WebViewTelemetrySyncEngine.updateSnapshot(
                LiveAccountTelemetry(
                    accountId, account.detectedModel, account.detectedEffort, account.threadContextTokens,
                    account.tokensUsed, true,
                    WebViewTelemetrySyncEngine.parseLimitResetEpochMs(pageTextSample, account.windowHours),
                    System.currentTimeMillis()
                )
            )
        }

        @JavascriptInterface
        fun saveBase64Download(fileName: String, mimeType: String, base64Data: String) {
            mainHandler.post { host.saveBase64Download(fileName, mimeType, base64Data) }
        }

        @JavascriptInterface
        fun conversationData(json: String) {
            runCatching {
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val title = o.optString("title").trim()
                    if (title.isNotEmpty()) {
                        db.saveConversation(accountId, label, title, o.optString("snippet"), o.optString("url"))
                    }
                }
            }
        }
    }

    private suspend fun readFiles(uris: List<Uri>): Pair<JSONArray, JSONArray>? = withContext(Dispatchers.IO) {
        runCatching {
            val files = JSONArray()
            val names = JSONArray()
            var total = 0
            for (uri in uris) {
                val name = PublicDownloadManager.resolveDisplayName(activity, uri)
                val ext = name.substringAfterLast('.', "").lowercase()
                val reported = activity.contentResolver.getType(uri).orEmpty()
                val mime = if (reported.isBlank() || reported == "application/octet-stream") {
                    PublicDownloadManager.mimeForExtensionFallback(ext)
                } else reported
                val bytes = activity.contentResolver.openInputStream(uri)!!.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        check(out.size() <= MAX_FILE_BYTES)
                    }
                    out.toByteArray()
                }
                total += bytes.size
                check(bytes.isNotEmpty() && total <= MAX_TOTAL_BYTES)
                files.put(
                    JSONObject().put("name", name).put("mime", mime)
                        .put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                )
                names.put(name)
            }
            files to names
        }.getOrNull()
    }

    private suspend fun hydrateCookies(manager: CookieManager, cookiesJson: String) {
        withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine<Unit> { cont ->
                manager.removeAllCookies { if (cont.isActive) cont.resume(Unit) }
            }
        }
        val root = runCatching { JSONObject(cookiesJson) }.getOrDefault(JSONObject())
        if (root.optBoolean("__vault_v2", false)) {
            val domains = root.optJSONObject("domains") ?: JSONObject()
            domains.keys().forEach { domain ->
                domains.optJSONObject(domain)?.let { applyCookies(manager, domain, it) }
            }
        } else {
            applyCookies(manager, ChatGptDomScripts.BASE_URL, root)
        }
        manager.flush()
        delay(250L)
    }

    private fun applyCookies(manager: CookieManager, domain: String, bucket: JSONObject) {
        val hostName = domain.substringAfter("://").substringBefore('/').removePrefix(".")
        val url = "https://$hostName"
        bucket.keys().forEach { name ->
            val value = bucket.optString(name)
            if (value.isNotEmpty() && !name.startsWith("__vault")) {
                val scopePart = if (name.startsWith("__Host-")) "" else "; Domain=$hostName"
                manager.setCookie(url, "$name=$value$scopePart; Path=/; Secure; SameSite=Lax")
            }
        }
    }

    private suspend fun eval(view: WebView, script: String): String =
        withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<String> { cont ->
                view.evaluateJavascript(script) { raw ->
                    if (cont.isActive) cont.resume(host.decodeJsString(raw))
                }
            }
        } ?: ""

    private fun destroy(worker: Worker) {
        worker.active = false
        val view = worker.view ?: return
        worker.view = null
        runCatching {
            (view.parent as? ViewGroup)?.removeView(view)
            view.removeJavascriptInterface("VaultBridge")
            view.stopLoading()
            view.destroy()
        }
    }

    private fun restoreContainer(current: Batch) {
        current.previousVisibility?.let { host.getWebContainer().visibility = it }
    }
}
