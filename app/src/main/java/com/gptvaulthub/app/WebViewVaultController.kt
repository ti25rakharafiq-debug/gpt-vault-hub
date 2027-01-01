package com.gptvaulthub.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Message
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

class WebViewVaultController(
    private val activity: AppCompatActivity,
    private val db: AccountDbHelper,
    private val sessions: SessionManager,
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onTabsChanged()
        fun onActiveStatusChanged(account: Account)
        fun onLocalStorageChanged(value: String)
        fun onAccountRateLimited(accountId: Long)
        fun onComposerDraft(text: String)
        fun onRequestFileChooser(intent: Intent, callback: ValueCallback<Array<Uri>>)
        fun onRequestMediaPermissions(permissions: Array<String>, onResult: (Boolean) -> Unit)
        fun onDownloadSaved(download: VaultDownload)
    }

    var activeWebView: WebView? = null
    var popupWebView: WebView? = null

    private var activeAccountId = 0L
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraFile: File? = null
    private var pendingPromptText: String? = null
    private var pendingSubmit = false
    @Volatile private var trustedPage = false
    @Volatile private var lastDraft = ""
    @Volatile private var localStorageValue = "{}"

    @SuppressLint("SetJavaScriptEnabled")
    fun createAndAttachWebView(
        container: FrameLayout,
        account: Account,
        url: String = ChatGptDomScripts.NEW_CHAT_URL,
        pendingPrompt: String? = null,
        autoSubmit: Boolean = false
    ) {
        destroyWebViews(container)
        activeAccountId = account.id
        localStorageValue = account.localStorageJson
        pendingPromptText = pendingPrompt
        pendingSubmit = autoSubmit
        trustedPage = isTrusted(url)

        val web = WebView(activity)
        configure(web)
        web.settings.setSupportMultipleWindows(true)
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.addJavascriptInterface(VaultBridge(account.id), "VaultBridge")

        val restore = ChatGptDomScripts.storageRestoreScript(account.localStorageJson)
        val documentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStart && restore.isNotBlank()) {
            // Restore once per tab session so newer values are not overwritten on reload.
            val once = "(function(){try{if(sessionStorage.getItem('__vaultRestored'))return;" +
                "sessionStorage.setItem('__vaultRestored','1');}catch(e){}\n" + restore + "\n})();"
            WebViewCompat.addDocumentStartJavaScript(web, once, setOf(ChatGptDomScripts.BASE_URL))
        }

        web.webViewClient = object : WebViewClient() {
            private var restored = documentStart

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url ?: return false
                val text = target.toString()
                if (text.startsWith("blob:") || text.startsWith("data:")) {
                    handleDownload(text, "", "", account)
                    return true
                }
                if (target.scheme != "http" && target.scheme != "https") {
                    openExternal(target)
                    return true
                }
                if (request.isForMainFrame && request.hasGesture() && !isTrusted(text) && !isAuthHost(target.host)) {
                    openExternal(target)
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                trustedPage = isTrusted(pageUrl)
                if (!restored && trustedPage && restore.isNotBlank()) {
                    restored = true
                    view?.evaluateJavascript(restore, null)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, pageUrl: String?, isReload: Boolean) {
                trustedPage = isTrusted(pageUrl)
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                if (view == null || view !== activeWebView || !isTrusted(pageUrl)) return
                view.evaluateJavascript(ChatGptDomScripts.hooksScript(), null)
                captureLocalStorageNow { callbacks.onTabsChanged() }
                pendingPromptText?.let { prompt ->
                    pendingPromptText = null
                    injectPromptWithHumanDelay(prompt)
                }
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                val target = filePathCallback ?: return false
                openFileChooser(target, fileChooserParams)
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                val pending = request ?: return
                activity.runOnUiThread { handlePermission(pending) }
            }

            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val child = createPopup(container, account)
                transport.webView = child
                resultMsg.sendToTarget()
                return true
            }
        }

        web.setDownloadListener { downloadUrl, _, disposition, mime, _ ->
            handleDownload(downloadUrl, disposition.orEmpty(), mime.orEmpty(), account)
        }

        activeWebView = web
        container.addView(web, FrameLayout.LayoutParams(-1, -1))
        web.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        ThemeManager.applyWebViewDarkMode(web, ThemeManager.isDarkActive(activity, db))
    }

    private fun createPopup(container: FrameLayout, account: Account): WebView {
        closePopup(container)
        val child = WebView(activity)
        configure(child)
        child.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                closePopup(container)
                captureLocalStorageNow { callbacks.onTabsChanged() }
            }
        }
        child.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                if (view !== popupWebView || pageUrl == null) return
                if (isTrusted(pageUrl) && !pageUrl.contains("/auth") && !pageUrl.contains("/login")) {
                    closePopup(container)
                    sessions.captureSession(account.id, localStorageValue)
                    activeWebView?.reload()
                    callbacks.onTabsChanged()
                }
            }
        }
        popupWebView = child
        container.addView(child, FrameLayout.LayoutParams(-1, -1))
        return child
    }

    private fun isTrusted(url: String?): Boolean {
        val uri = url?.let { Uri.parse(it) } ?: return false
        val host = uri.host ?: return false
        return uri.scheme == "https" && (host == "chatgpt.com" || host.endsWith(".chatgpt.com"))
    }

    private fun isAuthHost(host: String?): Boolean =
        host != null && (host in AUTH_HOSTS || host.endsWith(".openai.com"))

    private fun openExternal(uri: Uri) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { toast("Tidak ada aplikasi untuk membuka tautan.") }
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    private fun handlePermission(request: PermissionRequest) {
        val needed = mutableMapOf<String, String>()
        request.resources.forEach {
            if (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE) needed[it] = Manifest.permission.CAMERA
            if (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE) needed[it] = Manifest.permission.RECORD_AUDIO
        }
        if (needed.isEmpty() || !isTrusted(request.origin.toString())) {
            runCatching { request.deny() }
            return
        }
        fun finish() {
            activity.runOnUiThread {
                runCatching {
                    val allowed = needed.filterValues { granted(it) }.keys.toTypedArray()
                    if (allowed.isEmpty()) request.deny() else request.grant(allowed)
                }
            }
        }
        val missing = needed.values.filterNot { granted(it) }.toTypedArray()
        if (missing.isEmpty()) finish() else callbacks.onRequestMediaPermissions(missing) { finish() }
    }

    fun createCameraCaptureUri(): Uri? = runCatching {
        val dir = File(activity.filesDir, "downloads").apply { mkdirs() }
        val file = File(dir, "camera_${System.currentTimeMillis()}.jpg")
        cameraFile = file
        FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
    }.getOrNull()

    private fun openFileChooser(target: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams?) {
        fileCallback?.onReceiveValue(null)
        fileCallback = target
        val hasCamera = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        if (hasCamera && !granted(Manifest.permission.CAMERA)) {
            callbacks.onRequestMediaPermissions(arrayOf(Manifest.permission.CAMERA)) {
                activity.runOnUiThread { launchChooser(target, params, granted(Manifest.permission.CAMERA)) }
            }
        } else {
            launchChooser(target, params, hasCamera)
        }
    }

    private fun launchChooser(
        target: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams?,
        useCamera: Boolean
    ) {
        if (fileCallback !== target) return
        val accepted = params?.acceptTypes.orEmpty()
            .flatMap { it.split(",") }
            .map { it.trim().lowercase() }
            .mapNotNull {
                when {
                    it.contains("/") && it != "*/*" -> it
                    it.startsWith(".") -> PublicDownloadManager.mimeForExtensionFallback(it.drop(1))
                    else -> null
                }
            }
        val content = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, (accepted + COMMON_MIMES).distinct().toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        val chooser = Intent.createChooser(content, "Pilih File untuk ChatGPT")

        cameraFile = null
        var cameraUri: Uri? = null
        if (useCamera) {
            cameraUri = createCameraCaptureUri()
            cameraUri?.let { output ->
                val capture = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, output)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                capture.clipData = android.content.ClipData.newRawUri("camera", output)
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(capture))
            }
        }
        val photo = cameraFile
        val photoUri = cameraUri
        val wrapper = ValueCallback<Array<Uri>> { result ->
            if (fileCallback === target) {
                fileCallback = null
                val picked: Array<Uri>? = when {
                    result != null && result.isNotEmpty() -> result
                    photo != null && photo.length() > 0L && photoUri != null -> arrayOf(photoUri)
                    else -> null
                }
                target.onReceiveValue(picked)
            }
        }
        try {
            callbacks.onRequestFileChooser(chooser, wrapper)
        } catch (e: Exception) {
            wrapper.onReceiveValue(null)
            toast("Pemilih file tidak tersedia.")
        }
    }

    private fun handleDownload(url: String, disposition: String, mime: String, account: Account) {
        when {
            url.startsWith("data:") -> {
                val header = url.substringBefore(",")
                if (!header.endsWith(";base64")) {
                    toast("Format data URL tidak didukung.")
                    return
                }
                val type = header.removePrefix("data:").substringBefore(";").ifBlank { mime }
                persistBase64("chatgpt_${System.currentTimeMillis()}", type, url.substringAfter(","), account.label)
            }
            url.startsWith("blob:") -> {
                val js = "(function(){fetch(${JSONObject.quote(url)}).then(function(r){return r.blob();})" +
                    ".then(function(b){var f=new FileReader();f.onloadend=function(){" +
                    "VaultBridge.saveBase64Download('chatgpt_'+Date.now(),b.type||${JSONObject.quote(mime)}," +
                    "String(f.result).split(',')[1]||'');};f.readAsDataURL(b);});})();"
                activeWebView?.evaluateJavascript(js, null)
            }
            url.startsWith("http") -> PublicDownloadManager.downloadHttp(
                activity, db, url, disposition, mime,
                activeWebView?.settings?.userAgentString.orEmpty(), account.label,
                onDone = { saved -> deliverDownload(saved) }
            )
        }
    }

    private fun persistBase64(name: String, mime: String, data: String, label: String) {
        mainHandler.post {
            PublicDownloadManager.saveBase64(
                activity, db, name, mime, data, label,
                onDone = { saved -> deliverDownload(saved) }
            )
        }
    }

    private fun deliverDownload(saved: VaultDownload?) {
        if (saved != null) mainHandler.post { callbacks.onDownloadSaved(saved) }
    }

    fun captureLocalStorageNow(onCaptured: (String) -> Unit) {
        val web = activeWebView
        val id = activeAccountId
        if (web == null || !isTrusted(web.url)) {
            onCaptured(localStorageValue)
            return
        }
        web.evaluateJavascript("JSON.stringify(localStorage)") { raw ->
            val value = decode(raw)
            if (web === activeWebView && value.startsWith("{")) {
                localStorageValue = value
                sessions.captureSession(id, value)
                callbacks.onLocalStorageChanged(value)
            }
            onCaptured(value)
        }
    }

    fun injectPromptWithHumanDelay(prompt: String, attempt: Int = 0) {
        inject(prompt, pendingSubmit, attempt)
    }

    private fun inject(prompt: String, submit: Boolean, attempt: Int) {
        val web = activeWebView ?: return
        mainHandler.postDelayed({
            if (web !== activeWebView) return@postDelayed
            web.evaluateJavascript(ChatGptDomScripts.probeEditorReadyJs()) { raw ->
                if (isPositive(raw)) {
                    web.evaluateJavascript(ChatGptDomScripts.injectPromptJs(prompt)) {
                        pendingSubmit = false
                        if (submit) mainHandler.postDelayed({
                            if (web === activeWebView) {
                                web.evaluateJavascript(ChatGptDomScripts.clickSendJs(true), null)
                            }
                        }, 700L)
                    }
                } else if (attempt < 20) {
                    inject(prompt, submit, attempt + 1)
                } else {
                    toast("Kolom pesan ChatGPT belum siap.")
                }
            }
        }, if (attempt == 0) 600L else 500L)
    }

    private fun isPositive(raw: String?): Boolean {
        val value = decode(raw).trim().lowercase()
        return value !in setOf("", "null", "false", "0") && !value.replace(" ", "").contains("\"ready\":false")
    }

    private fun decode(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return runCatching { JSONTokener(raw).nextValue().toString() }.getOrDefault(raw)
    }

    fun extractConversation(onResult: (String) -> Unit) {
        val web = activeWebView
        if (web == null) onResult("")
        else web.evaluateJavascript(ChatGptDomScripts.extractConversationJs()) { onResult(decode(it)) }
    }

    fun injectSharedContent(sharedText: String?, sharedUris: List<Uri>) {
        fun addText() {
            if (!sharedText.isNullOrBlank()) inject(sharedText, false, 0)
        }
        if (sharedUris.isEmpty()) addText()
        else attachUrisToCurrentWebView(sharedUris) { ok ->
            if (!ok) toast("Lampiran belum terverifikasi, periksa sebelum mengirim.")
            addText()
        }
    }

    fun attachUrisToCurrentWebView(uris: List<Uri>, onAttached: (Boolean) -> Unit) {
        val web = activeWebView
        if (web == null || uris.isEmpty()) {
            onAttached(false)
            return
        }
        scope.launch {
            val built = withContext(Dispatchers.IO) { runCatching { buildPayload(uris) } }
            val payload = built.getOrNull()
            if (payload == null) {
                toast(built.exceptionOrNull()?.message ?: "File gagal dibaca.")
                onAttached(false)
            } else {
                uploadWhenReady(web, payload.first, payload.second, 0, onAttached)
            }
        }
    }

    private fun buildPayload(uris: List<Uri>): Pair<String, String> {
        val files = JSONArray()
        val names = JSONArray()
        var total = 0
        uris.forEach { uri ->
            val name = PublicDownloadManager.resolveDisplayName(activity, uri)
            val mime = activity.contentResolver.getType(uri)
                ?: PublicDownloadManager.mimeForExtensionFallback(name.substringAfterLast('.', ""))
            val out = ByteArrayOutputStream()
            val input = activity.contentResolver.openInputStream(uri) ?: error("File tidak bisa dibuka: $name")
            input.use { stream ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= MAX_SHARE_BYTES) { "Total lampiran melebihi 20 MB." }
                    out.write(buffer, 0, read)
                }
            }
            files.put(
                JSONObject().put("name", name).put("mimeType", mime)
                    .put("base64", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
            )
            names.put(name)
        }
        return files.toString() to names.toString()
    }

    private fun uploadWhenReady(web: WebView, files: String, names: String, attempt: Int, done: (Boolean) -> Unit) {
        mainHandler.postDelayed({
            if (web !== activeWebView) {
                done(false)
                return@postDelayed
            }
            web.evaluateJavascript(ChatGptDomScripts.probeEditorReadyJs()) { raw ->
                when {
                    isPositive(raw) -> web.evaluateJavascript(ChatGptDomScripts.universalFileUploadJs(files)) {
                        mainHandler.postDelayed({
                            if (web !== activeWebView) done(false)
                            else web.evaluateJavascript(ChatGptDomScripts.verifyAttachmentChipJs(names)) {
                                done(isPositive(it))
                            }
                        }, 1500L)
                    }
                    attempt < 20 -> uploadWhenReady(web, files, names, attempt + 1, done)
                    else -> done(false)
                }
            }
        }, 500L)
    }

    fun applyDarkMode(isDark: Boolean) {
        listOfNotNull(activeWebView, popupWebView).forEach { ThemeManager.applyWebViewDarkMode(it, isDark) }
    }

    fun canGoBack(): Boolean = popupWebView != null || activeWebView?.canGoBack() == true

    fun goBack() {
        val popup = popupWebView
        if (popup != null) {
            if (popup.canGoBack()) popup.goBack() else closePopup(popup.parent as? FrameLayout)
        } else {
            activeWebView?.goBack()
        }
    }

    fun closePopup(container: FrameLayout?) {
        val popup = popupWebView ?: return
        popupWebView = null
        container?.removeView(popup)
        release(popup)
    }

    fun destroyWebViews(container: FrameLayout) {
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        pendingPromptText = null
        pendingSubmit = false
        trustedPage = false
        lastDraft = ""
        closePopup(container)
        activeWebView?.let {
            activeWebView = null
            it.removeJavascriptInterface("VaultBridge")
            container.removeView(it)
            release(it)
        }
    }

    private fun release(web: WebView) {
        web.stopLoading()
        web.setDownloadListener(null)
        web.webChromeClient = null
        web.webViewClient = WebViewClient()
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() }
    }

    private fun refreshUi(accountId: Long) {
        mainHandler.post {
            db.account(accountId)?.let { if (accountId == activeAccountId) callbacks.onActiveStatusChanged(it) }
            callbacks.onTabsChanged()
        }
    }

    private fun tokenizerMode() = db.setting("tokenizer_mode").ifBlank { GptTokenMeter.MODE_O200K }

    private inner class VaultBridge(private val accountId: Long) {
        private fun allowed() = trustedPage && accountId == activeAccountId

        @JavascriptInterface
        fun captureStorage(value: String) {
            if (!allowed() || !value.trim().startsWith("{")) return
            localStorageValue = value
            sessions.captureSession(accountId, value)
            mainHandler.post { callbacks.onLocalStorageChanged(value) }
        }

        @JavascriptInterface
        fun promptSubmitted(promptText: String, telemetryJson: String) {
            if (!allowed()) return
            val account = db.account(accountId) ?: return
            val mode = tokenizerMode()
            val telemetry = GptTokenMeter.parseTelemetryJson(
                telemetryJson, account.detectedModel, account.detectedEffort, mode
            )
            val promptTokens = GptTokenMeter.estimateBpeTokens(promptText.ifBlank { lastDraft }, mode)
            val cost = GptTokenMeter.computeWeightedTurnCost(
                promptTokens, telemetry.threadContextTokens,
                (promptTokens * 1.4).toInt().coerceIn(220, 1400),
                telemetry.modelName, telemetry.effortLevel, telemetry.thinkingSeconds
            )
            db.incrementPrompt(accountId)
            db.recordTokenUsage(
                accountId, cost, telemetry.modelName, telemetry.effortLevel,
                telemetry.threadContextTokens + promptTokens
            )
            db.account(accountId)?.let { QuotaResetReceiver.schedule(activity, it.id, it.label, it.resetTs) }
            refreshUi(accountId)
        }

        @JavascriptInterface
        fun onTelemetryUpdate(telemetryJson: String, completed: Boolean) {
            if (!allowed()) return
            val account = db.account(accountId) ?: return
            val telemetry = GptTokenMeter.parseTelemetryJson(
                telemetryJson, account.detectedModel, account.detectedEffort, tokenizerMode()
            )
            if (completed && telemetry.lastAssistantTokens > 0) {
                val bonus = GptTokenMeter.computeWeightedTurnCost(
                    0, 0, (telemetry.lastAssistantTokens - 320).coerceAtLeast(0),
                    telemetry.modelName, telemetry.effortLevel, telemetry.thinkingSeconds
                )
                db.recordTokenUsage(
                    accountId, bonus, telemetry.modelName, telemetry.effortLevel, telemetry.threadContextTokens
                )
            } else {
                db.updateDetectedTelemetry(
                    accountId, telemetry.modelName, telemetry.effortLevel, telemetry.threadContextTokens
                )
            }
            refreshUi(accountId)
        }

        @JavascriptInterface
        fun draft(value: String) {
            if (!allowed()) return
            lastDraft = value
            mainHandler.post { callbacks.onComposerDraft(value) }
        }

        @JavascriptInterface
        fun detectedEmail(email: String) {
            val clean = email.trim()
            if (!allowed() || !clean.contains("@") || clean.contains("example.com")) return
            db.saveDetectedEmail(accountId, clean)
            mainHandler.post { callbacks.onTabsChanged() }
        }

        @JavascriptInterface
        fun confirmLogout() {
            if (!allowed()) return
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                val palette = ThemeManager.palette(activity, db)
                val message = TextView(activity).apply {
                    text = "Keluar akan mengakhiri sesi akun ini. Lanjutkan?"
                    setTextColor(palette.textPrimary)
                    val pad = ThemeManager.dp(activity, 20)
                    setPadding(pad, pad / 2, pad, pad / 2)
                }
                DownloadAndSearchDialogs.showThemed(
                    activity, palette, "Konfirmasi Keluar", message, "Keluar", "Batal"
                ) {
                    activeWebView?.evaluateJavascript(
                        "window.__vaultAllowLogout=true;if(window.__vaultLogoutTarget)window.__vaultLogoutTarget.click();",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun saveBase64Download(fileName: String, mimeType: String, base64Data: String) {
            if (!allowed()) return
            val label = db.account(accountId)?.label ?: "Akun"
            persistBase64(fileName, mimeType, base64Data, label)
        }

        @JavascriptInterface
        fun rateLimited(pageText: String) {
            if (!allowed()) return
            val account = db.account(accountId) ?: return
            if (account.isLimited) return
            val resetAt = WebViewTelemetrySyncEngine.parseLimitResetEpochMs(pageText, account.windowHours)
            db.setLimited(accountId, true)
            db.recordTokenUsage(
                accountId, 0, account.detectedModel, account.detectedEffort,
                account.threadContextTokens, markLimited = true
            )
            WebViewTelemetrySyncEngine.updateSnapshot(
                LiveAccountTelemetry(
                    accountId, account.detectedModel, account.detectedEffort, account.threadContextTokens,
                    account.tokensUsed, true, resetAt, System.currentTimeMillis()
                )
            )
            QuotaResetReceiver.schedule(activity, accountId, account.label, resetAt)
            mainHandler.post { callbacks.onAccountRateLimited(accountId) }
            refreshUi(accountId)
        }

        @JavascriptInterface
        fun rateLimited() = rateLimited("")

        @JavascriptInterface
        fun conversationData(json: String) {
            if (!allowed()) return
            val account = db.account(accountId) ?: return
            runCatching {
                val items = if (json.trim().startsWith("[")) JSONArray(json) else JSONArray().put(JSONObject(json))
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val snippet = item.optString("snippet").trim()
                    if (title.isNotBlank() || snippet.isNotBlank()) {
                        db.saveConversation(accountId, account.label, title, snippet, item.optString("url"))
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_SHARE_BYTES = 20 * 1024 * 1024
        val AUTH_HOSTS = setOf(
            "auth.openai.com", "accounts.google.com", "appleid.apple.com", "login.microsoftonline.com"
        )
        val COMMON_MIMES = listOf(
            "image/*", "audio/*", "application/pdf", "text/plain", "text/csv", "text/markdown",
            "application/json", "application/zip", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        )
    }
}
