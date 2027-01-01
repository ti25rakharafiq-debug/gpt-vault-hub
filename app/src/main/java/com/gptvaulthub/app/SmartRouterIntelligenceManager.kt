package com.gptvaulthub.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FailoverCandidate(
    val failedAccountId: Long,
    val failedAccountLabel: String,
    val backupAccount: Account,
    val backupQuotaPct: Int,
    val taskItem: OrchestratorTaskItem
)

data class CachedBatchEntry(
    val signature: String,
    val masterPrompt: String,
    val outputs: List<String>,
    val createdAt: Long
)

class SmartRouterIntelligenceManager(
    private val activity: AppCompatActivity,
    private val db: AccountDbHelper,
    private val scope: CoroutineScope,
    private val mainHandler: Handler
) {
    private companion object {
        const val CACHE_FILE = "gpt_semantic_cache.json"
        const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        const val CACHE_MAX_ENTRIES = 40
        const val MIN_BACKUP_QUOTA_PCT = 10
    }

    private val client = AiOrchestratorClient()
    private val cacheLock = Any()
    private val fileLock = Any()
    private var cacheLoaded = false
    private val cache = object : LinkedHashMap<String, CachedBatchEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedBatchEntry>?): Boolean =
            size > CACHE_MAX_ENTRIES
    }

    private fun dp(value: Int): Int = ThemeManager.dp(activity, value)

    // ---------------------------------------------------------------- Semantic cache

    fun computeAttachmentSignature(uris: List<Uri>): String {
        if (uris.isEmpty()) return ""
        return uris.map { uri ->
            var name = uri.lastPathSegment ?: "file"
            var size = -1L
            var modified = -1L
            runCatching {
                activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex >= 0) size = cursor.getLong(sizeIndex)
                        val modifiedIndex = cursor.getColumnIndex("last_modified")
                        if (modifiedIndex >= 0) modified = cursor.getLong(modifiedIndex)
                    }
                }
            }
            "$uri|$name|$size|$modified"
        }.sorted().joinToString("\n")
    }

    fun lookupSemanticCache(prompt: String, attachmentSig: String): CachedBatchEntry? {
        val key = cacheKey(prompt, attachmentSig) ?: return null
        synchronized(cacheLock) {
            loadCacheIfNeeded()
            val entry = cache[key] ?: return null
            if (isExpired(entry)) {
                cache.remove(key)
                return null
            }
            return entry
        }
    }

    fun saveToSemanticCache(prompt: String, attachmentSig: String, outputs: List<String>) {
        val key = cacheKey(prompt, attachmentSig) ?: return
        // Batch yang belum lengkap tidak disimpan supaya urutan output tetap cocok.
        if (outputs.isEmpty() || outputs.any { it.isBlank() }) return
        synchronized(cacheLock) {
            loadCacheIfNeeded()
            cache[key] = CachedBatchEntry(key, prompt, outputs.toList(), System.currentTimeMillis())
        }
        scope.launch(Dispatchers.IO) { persistCache() }
    }

    private fun cacheKey(prompt: String, attachmentSig: String): String? {
        val normalized = prompt.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (normalized.isBlank()) return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$normalized\u0000$attachmentSig".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun isExpired(entry: CachedBatchEntry): Boolean {
        val age = System.currentTimeMillis() - entry.createdAt
        return age < 0 || age > CACHE_TTL_MS
    }

    private fun loadCacheIfNeeded() {
        if (cacheLoaded) return
        cacheLoaded = true
        runCatching {
            val file = File(activity.filesDir, CACHE_FILE)
            if (!file.exists()) return
            val array = JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val outputsJson = obj.optJSONArray("outputs") ?: continue
                val entry = CachedBatchEntry(
                    signature = obj.optString("signature"),
                    masterPrompt = obj.optString("masterPrompt"),
                    outputs = (0 until outputsJson.length()).map { outputsJson.optString(it) },
                    createdAt = obj.optLong("createdAt")
                )
                if (entry.signature.isNotBlank() && !isExpired(entry)) cache[entry.signature] = entry
            }
        }
    }

    private fun persistCache() {
        synchronized(fileLock) {
            val snapshot = synchronized(cacheLock) { cache.values.filter { !isExpired(it) } }
            runCatching {
                val array = JSONArray()
                snapshot.forEach { entry ->
                    array.put(
                        JSONObject()
                            .put("signature", entry.signature)
                            .put("masterPrompt", entry.masterPrompt)
                            .put("outputs", JSONArray(entry.outputs))
                            .put("createdAt", entry.createdAt)
                    )
                }
                val temp = File(activity.filesDir, "$CACHE_FILE.tmp")
                temp.writeText(array.toString(), Charsets.UTF_8)
                val target = File(activity.filesDir, CACHE_FILE)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            }
        }
    }

    // ---------------------------------------------------------------- Failover

    fun findFailoverCandidate(
        failedAccountId: Long,
        allAccounts: List<Account>,
        activeBatchIds: Set<Long>,
        taskItem: OrchestratorTaskItem
    ): FailoverCandidate? {
        val now = System.currentTimeMillis()
        val best = allAccounts
            .filter { account ->
                account.id != failedAccountId &&
                    account.id !in activeBatchIds &&
                    hasSession(account.cookiesJson) &&
                    !account.isLimited &&
                    account.cooldownUntil <= now
            }
            .map { it to remainingQuotaPct(it) }
            .filter { it.second >= MIN_BACKUP_QUOTA_PCT }
            .maxWithOrNull(compareBy<Pair<Account, Int>>({ it.second }, { it.first.healthScore }))
            ?: return null

        return FailoverCandidate(
            failedAccountId = failedAccountId,
            failedAccountLabel = allAccounts.firstOrNull { it.id == failedAccountId }?.label
                ?: taskItem.accountLabel,
            backupAccount = best.first,
            backupQuotaPct = best.second,
            taskItem = taskItem
        )
    }

    private fun hasSession(cookiesJson: String): Boolean {
        val value = cookiesJson.trim()
        return value.isNotBlank() && value != "{}" && value != "[]"
    }

    private fun remainingQuotaPct(account: Account): Int {
        val snapshot = GptTokenMeter.snapshot(account)
        if (snapshot.isLimited) return 0
        val tokenPct = (100 - snapshot.usagePercent).coerceIn(0, 100)
        if (account.maxMessages <= 0) return tokenPct
        val messagePct = ((account.maxMessages - account.promptCount) * 100 / account.maxMessages)
            .coerceIn(0, 100)
        return minOf(tokenPct, messagePct)
    }

    fun showFailoverConfirmationBanner(
        hostContainer: LinearLayout,
        candidate: FailoverCandidate,
        onApproved: (FailoverCandidate) -> Unit,
        onDismissed: () -> Unit
    ) {
        mainHandler.post {
            if (!isActivityAlive()) return@post
            val bannerTag = "failover_banner_${candidate.failedAccountId}"
            val existing: View? = hostContainer.findViewWithTag(bannerTag)
            if (existing != null) return@post
            val palette = ThemeManager.palette(activity, db)

            val banner = LinearLayout(activity).apply {
                tag = bannerTag
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = ThemeManager.cardBg(palette.warningBg, palette.warning)
            }
            banner.addView(label(
                "⚠️ ${candidate.failedAccountLabel} terkena limit. Alihkan \"${candidate.taskItem.taskTitle}\" ke " +
                    "${candidate.backupAccount.label} (sisa kuota ${candidate.backupQuotaPct}%)?",
                12.5f, palette.textPrimary, bold = true
            ))

            val buttons = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setGravity(Gravity.END)
                setPadding(0, dp(8), 0, 0)
            }
            buttons.addView(
                button("Abaikan", palette.surface, palette.textSecondary, palette.border) {
                    hostContainer.removeView(banner)
                    onDismissed()
                },
                LinearLayout.LayoutParams(-2, dp(38)).apply { setMargins(0, 0, dp(8), 0) }
            )
            buttons.addView(
                button("Ya, Alihkan", palette.warning, readableOn(palette.warning), palette.warning) {
                    hostContainer.removeView(banner)
                    onApproved(candidate)
                },
                LinearLayout.LayoutParams(-2, dp(38))
            )
            banner.addView(buttons)
            hostContainer.addView(
                banner, 0,
                LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) }
            )
        }
    }

    // ---------------------------------------------------------------- Synthesis merger

    fun launchSynthesisMerger(
        masterPrompt: String,
        items: List<OrchestratorTaskItem>,
        outputsByAccountId: Map<Long, String>,
        aiApiKey: String,
        onSendToGpt: ((String) -> Unit)? = null
    ) {
        val sections = items.mapNotNull { item ->
            val output = outputsByAccountId[item.accountId]?.trim().orEmpty()
            if (output.isEmpty()) null else "${item.accountLabel} — ${item.taskTitle}" to output
        }
        if (sections.isEmpty()) {
            toast("Belum ada jawaban selesai dari akun ChatGPT untuk digabungkan.")
            return
        }
        if (!isActivityAlive()) return

        val palette = ThemeManager.palette(activity, db)
        val progressCard = card(palette)
        progressCard.addView(label("✨ Menggabungkan ${sections.size} jawaban…", 15f, palette.textPrimary, bold = true))
        progressCard.addView(
            label("Proses ini tidak memakai kuota akun ChatGPT.", 12f, palette.textSecondary).apply {
                setPadding(0, dp(6), 0, dp(10))
            }
        )
        val progress = dialogFor(progressCard)
        progress.setCancelable(false)

        val job = scope.launch(Dispatchers.Main) {
            val result = client.synthesizeOutputs(
                apiKey = aiApiKey.ifBlank { db.setting("ai_api_key") },
                preferredModel = db.setting("ai_model"),
                masterPrompt = masterPrompt,
                sectionTexts = sections,
                baseUrl = db.setting("ai_base_url"),
                backupModel = db.setting("ai_backup_model")
            )
            if (!isActivityAlive()) return@launch
            runCatching { progress.dismiss() }
            if (result.ok) showSynthesisResult(result, onSendToGpt) else toast(result.errorDetail)
        }
        progressCard.addView(
            button("Batal", palette.surface, palette.textSecondary, palette.border) {
                job.cancel()
                progress.dismiss()
            },
            LinearLayout.LayoutParams(-1, dp(40))
        )
        progress.show()
    }

    private fun showSynthesisResult(result: AiCallResult, onSendToGpt: ((String) -> Unit)?) {
        val palette = ThemeManager.palette(activity, db)
        val merged = result.text
        val root = card(palette)
        val dialog = dialogFor(root)

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setGravity(Gravity.CENTER_VERTICAL)
        }
        header.addView(
            label("✨ Hasil Sintesis AI", 16f, palette.textPrimary, bold = true),
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        header.addView(
            button("✕", palette.surface, palette.textSecondary, palette.border) { dialog.dismiss() },
            LinearLayout.LayoutParams(dp(36), dp(36))
        )
        root.addView(header)

        val isLocal = result.errorDetail.isNotBlank()
        val info = if (isLocal) {
            "${result.usedModel} • ${result.errorDetail}"
        } else {
            "${result.usedModel} • ${"%.1f".format(Locale.US, result.latencyMs / 1000.0)} dtk"
        }
        root.addView(
            label(info, 11f, if (isLocal) palette.warning else palette.success, bold = true).apply {
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = ThemeManager.cardBg(
                    if (isLocal) palette.warningBg else palette.successBg,
                    if (isLocal) palette.warning else palette.success,
                    10
                )
            },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(10)) }
        )

        val content = label(merged, 13f, palette.textPrimary).apply {
            setTextIsSelectable(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val scroll = ScrollView(activity).apply {
            background = ThemeManager.cardBg(palette.surface, palette.border, 12)
            addView(content)
        }
        val scrollHeight = (activity.resources.displayMetrics.heightPixels * 0.48f).toInt()
        root.addView(
            scroll,
            LinearLayout.LayoutParams(-1, scrollHeight).apply { setMargins(0, 0, 0, dp(10)) }
        )

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            button("Salin", palette.accentSoft, palette.accent, palette.accent) { copyToClipboard(merged) },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(0, 0, dp(6), 0) }
        )
        row.addView(
            button("Simpan ke /Download/", palette.successBg, palette.success, palette.success) {
                saveToDownloads(merged)
            },
            LinearLayout.LayoutParams(0, dp(42), 1.4f)
        )
        root.addView(row)

        if (onSendToGpt != null) {
            root.addView(
                button("Kirim Ulang ke ChatGPT", palette.accent, readableOn(palette.accent), palette.accent) {
                    dialog.dismiss()
                    onSendToGpt(merged)
                },
                LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(0, dp(6), 0, 0) }
            )
        }
        dialog.show()
    }

    private fun copyToClipboard(text: String) {
        runCatching {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("GPT Vault Hub", text))
        }.onSuccess {
            toast("Hasil sintesis disalin.")
        }.onFailure {
            toast("Teks terlalu besar untuk disalin. Simpan sebagai file saja.")
        }
    }

    private fun saveToDownloads(content: String) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val saved = runCatching {
            PublicDownloadManager.saveTextFile(
                activity, db, "GPTVault_Sintesis_$stamp.md", "text/markdown", content, "AI Synthesis Merger"
            )
        }.getOrNull()
        toast(
            if (saved != null) "Tersimpan di Download/${saved.fileName}"
            else "Gagal menyimpan. Periksa izin penyimpanan."
        )
    }

    // ---------------------------------------------------------------- UI helpers

    private fun isActivityAlive(): Boolean = !activity.isFinishing && !activity.isDestroyed

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    private fun readableOn(fill: Int): Int {
        val luminance = 0.299 * Color.red(fill) + 0.587 * Color.green(fill) + 0.114 * Color.blue(fill)
        return if (luminance > 150) Color.BLACK else Color.WHITE
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(dp(2).toFloat(), 1f)
        }

    private fun button(value: String, fill: Int, textColor: Int, stroke: Int, onClick: () -> Unit): Button =
        Button(activity).apply {
            text = value
            setAllCaps(false)
            textSize = 12f
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            ThemeManager.stylePill(this, fill, textColor, stroke, 12)
            setOnClickListener { onClick() }
        }

    private fun card(palette: ThemeManager.Palette): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = ThemeManager.cardBg(palette.card, palette.border, 20)
        }

    private fun dialogFor(view: View): AlertDialog {
        val dialog = AlertDialog.Builder(activity).setView(view).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        return dialog
    }
}
