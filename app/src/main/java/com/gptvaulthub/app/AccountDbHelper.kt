package com.gptvaulthub.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

class AccountDbHelper(private val context: Context) : SQLiteOpenHelper(context, "gpt_vault.db", null, 1) {

    private val defaultPresetAccounts = listOf(
        "Akun 01" to "#A5B4FC",
        "Akun 02" to "#86EFAC",
        "Akun 03" to "#FDE68A",
        "Akun 04" to "#7DD3FC",
        "Akun 05" to "#D8B4FE",
        "Akun 06" to "#FDA4AF"
    )

    private val defaultSettings = listOf(
        "ai_provider" to "gemini",
        "ai_base_url" to "https://generativelanguage.googleapis.com/v1beta/openai",
        "ai_api_key" to "",
        "ai_model" to "gemini-2.5-flash-lite",
        "ai_backup_model" to "gemini-2.5-flash",
        "router_preset" to "smart_auto",
        "router_strategy" to RouterStrategies.SELECTIVE,
        "router_rr_index" to "0",
        "default_limit" to "40",
        "default_window_hours" to "3",
        "default_token_budget" to "60000",
        "hide_limited_tabs" to "0",
        "app_pin" to "",
        "biometric_enabled" to "0",
        "context_handoff_enabled" to "1",
        "theme_mode" to ThemeManager.MODE_SYSTEM,
        "tokenizer_mode" to "o200k_base"
    )

    private val colorHexRegex = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE accounts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                label TEXT NOT NULL,
                cookies_json TEXT NOT NULL DEFAULT '{}',
                local_storage_json TEXT NOT NULL DEFAULT '{}',
                prompt_count INTEGER NOT NULL DEFAULT 0,
                max_messages INTEGER NOT NULL DEFAULT 40,
                reset_ts INTEGER NOT NULL DEFAULT 0,
                is_limited INTEGER NOT NULL DEFAULT 0,
                detected_email TEXT NOT NULL DEFAULT '',
                tab_color TEXT NOT NULL DEFAULT '#A5B4FC',
                sort_order INTEGER NOT NULL DEFAULT 0,
                fingerprint_profile INTEGER NOT NULL DEFAULT 0,
                health_score INTEGER NOT NULL DEFAULT 100,
                total_success INTEGER NOT NULL DEFAULT 0,
                total_errors INTEGER NOT NULL DEFAULT 0,
                last_latency_ms INTEGER NOT NULL DEFAULT 0,
                cooldown_until INTEGER NOT NULL DEFAULT 0,
                tokens_used INTEGER NOT NULL DEFAULT 0,
                tokens_budget INTEGER NOT NULL DEFAULT 60000,
                window_hours INTEGER NOT NULL DEFAULT 3,
                detected_model TEXT NOT NULL DEFAULT 'GPT-4o',
                detected_effort TEXT NOT NULL DEFAULT 'Sedang',
                thread_context_tokens INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS unified_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                routed_account TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_downloads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                file_name TEXT NOT NULL,
                file_path TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                source_account TEXT NOT NULL,
                file_size INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                content_uri TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS account_conversations (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id INTEGER NOT NULL,
                account_label TEXT NOT NULL,
                title TEXT NOT NULL,
                snippet TEXT NOT NULL,
                url TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        defaultPresetAccounts.forEachIndexed { index, (label, color) ->
            insertPresetAccount(db, label, color, index)
        }
        defaultSettings.forEach { (key, value) ->
            insertSetting(db, key, value)
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        addColumnIfMissing(db, "accounts", "detected_email", "TEXT NOT NULL DEFAULT ''")
        addColumnIfMissing(db, "accounts", "tab_color", "TEXT NOT NULL DEFAULT '#A5B4FC'")
        addColumnIfMissing(db, "accounts", "sort_order", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "fingerprint_profile", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "health_score", "INTEGER NOT NULL DEFAULT 100")
        addColumnIfMissing(db, "accounts", "total_success", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "total_errors", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "last_latency_ms", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "cooldown_until", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "tokens_used", "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, "accounts", "tokens_budget", "INTEGER NOT NULL DEFAULT 60000")
        addColumnIfMissing(db, "accounts", "window_hours", "INTEGER NOT NULL DEFAULT 3")
        addColumnIfMissing(db, "accounts", "detected_model", "TEXT NOT NULL DEFAULT 'GPT-4o'")
        addColumnIfMissing(db, "accounts", "detected_effort", "TEXT NOT NULL DEFAULT 'Sedang'")
        addColumnIfMissing(db, "accounts", "thread_context_tokens", "INTEGER NOT NULL DEFAULT 0")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS unified_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                routed_account TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_downloads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                file_name TEXT NOT NULL,
                file_path TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                source_account TEXT NOT NULL,
                file_size INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                content_uri TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        addColumnIfMissing(db, "vault_downloads", "content_uri", "TEXT NOT NULL DEFAULT ''")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS account_conversations (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id INTEGER NOT NULL,
                account_label TEXT NOT NULL,
                title TEXT NOT NULL,
                snippet TEXT NOT NULL,
                url TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        addColumnIfMissing(db, "account_conversations", "url", "TEXT NOT NULL DEFAULT ''")

        defaultSettings.forEach { (key, value) ->
            if (!hasSetting(db, key)) insertSetting(db, key, value)
        }
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, definition: String) {
        val exists = db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == column) found = true
            }
            found
        }
        if (!exists) {
            db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
        }
    }

    private fun hasSetting(db: SQLiteDatabase, key: String): Boolean =
        db.query("settings", arrayOf("key"), "key=?", arrayOf(key), null, null, null).use {
            it.moveToFirst()
        }

    private fun insertPresetAccount(db: SQLiteDatabase, label: String, color: String, order: Int) {
        val values = ContentValues().apply {
            put("label", label)
            put("tab_color", color)
            put("sort_order", order)
            put("fingerprint_profile", order % DeviceProfiles.ALL.size)
            put("max_messages", 40)
            put("window_hours", 3)
            put("tokens_budget", 60_000)
            put("detected_model", "GPT-4o")
            put("detected_effort", "Sedang")
        }
        db.insert("accounts", null, values)
    }

    private fun insertSetting(db: SQLiteDatabase, key: String, value: String) {
        db.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    private fun sanitizeJsonString(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "{}"
        return runCatching {
            if (trimmed.startsWith("[")) {
                JSONArray(trimmed).toString()
            } else {
                JSONObject(trimmed).toString()
            }
        }.getOrElse { "{}" }
    }

    private fun readJsonFieldString(item: JSONObject, key: String): String {
        val raw = item.opt(key) ?: return "{}"
        return when (raw) {
            is JSONObject -> raw.toString()
            is JSONArray -> raw.toString()
            is String -> sanitizeJsonString(raw)
            else -> "{}"
        }
    }

    private fun readBooleanField(item: JSONObject, key: String): Boolean {
        val raw = item.opt(key) ?: return false
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("true", ignoreCase = true) || raw.trim() == "1"
            else -> false
        }
    }

    private fun sanitizeColor(raw: String, fallback: String): String {
        val candidate = raw.trim()
        return if (colorHexRegex.matches(candidate)) candidate else fallback
    }

    fun accounts(): List<Account> {
        val result = mutableListOf<Account>()
        readableDatabase.query("accounts", null, null, null, null, null, "sort_order ASC, id ASC").use { cursor ->
            while (cursor.moveToNext()) result += cursor.toAccount()
        }
        return result
    }

    fun account(id: Long): Account? =
        readableDatabase.query("accounts", null, "id=?", arrayOf(id.toString()), null, null, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.toAccount() else null
        }

    fun addAccount(label: String, fingerprintProfile: Int = -1): Long {
        val existing = accounts()
        val order = existing.size
        val palette = ThemeManager.PASTEL_LIGHT_HEX
        val safeLabel = label.trim().ifBlank { "Akun ${order + 1}" }.take(80)
        val totalProfiles = DeviceProfiles.ALL.size
        val resolvedProfile = if (fingerprintProfile in 0 until totalProfiles) {
            fingerprintProfile
        } else {
            val used = existing.map { it.fingerprintProfile }.toSet()
            (0 until totalProfiles).firstOrNull { it !in used } ?: (order % totalProfiles)
        }
        val defLimit = (setting("default_limit").toIntOrNull() ?: 40).coerceAtLeast(1)
        val defWindow = (setting("default_window_hours").toIntOrNull() ?: 3).coerceIn(1, 168)
        val defBudget = (setting("default_token_budget").toIntOrNull() ?: 60_000).coerceAtLeast(5_000)

        return writableDatabase.insert(
            "accounts",
            null,
            ContentValues().apply {
                put("label", safeLabel)
                put("tab_color", palette[order % palette.size])
                put("sort_order", order)
                put("fingerprint_profile", resolvedProfile)
                put("max_messages", defLimit)
                put("window_hours", defWindow)
                put("tokens_budget", defBudget)
                put("detected_model", "GPT-4o")
                put("detected_effort", "Sedang")
            }
        )
    }

    fun updateFingerprintProfile(id: Long, fingerprintProfile: Int) {
        val totalProfiles = DeviceProfiles.ALL.size
        val resolved = if (fingerprintProfile in 0 until totalProfiles) {
            fingerprintProfile
        } else {
            val used = accounts().filter { it.id != id }.map { it.fingerprintProfile }.toSet()
            val fallback = (((id % totalProfiles.toLong()).toInt()) + totalProfiles) % totalProfiles
            (0 until totalProfiles).firstOrNull { it !in used } ?: fallback
        }
        writableDatabase.update(
            "accounts",
            ContentValues().apply { put("fingerprint_profile", resolved) },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun updateAccountLabel(id: Long, label: String) {
        val safeLabel = label.trim().take(80)
        if (safeLabel.isEmpty()) return
        writableDatabase.update(
            "accounts",
            ContentValues().apply { put("label", safeLabel) },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun deleteAccount(id: Long) {
        writableDatabase.delete("account_conversations", "account_id=?", arrayOf(id.toString()))
        writableDatabase.delete("accounts", "id=?", arrayOf(id.toString()))
    }

    fun saveSession(id: Long, cookiesJson: String, localStorageJson: String) {
        val safeCookies = sanitizeJsonString(cookiesJson)
        val safeStorage = sanitizeJsonString(localStorageJson)
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("cookies_json", safeCookies)
                put("local_storage_json", safeStorage)
            },
            "id=?",
            arrayOf(id.toString())
        )
        runCatching {
            val snapshot = exportJson(selectedAccountIds = null, includeApiKey = false).toString(2)
            PrivateSessionVault.write(context, snapshot)
        }
    }

    fun clearSession(id: Long) = saveSession(id, "{}", "{}")

    fun saveDetectedEmail(id: Long, email: String) {
        val safeEmail = email.trim().take(120)
        writableDatabase.update(
            "accounts",
            ContentValues().apply { put("detected_email", safeEmail) },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun setTabColor(id: Long, color: String) {
        val safeColor = sanitizeColor(color, ThemeManager.PASTEL_LIGHT_HEX.first())
        writableDatabase.update(
            "accounts",
            ContentValues().apply { put("tab_color", safeColor) },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun moveAccount(id: Long, direction: Int) {
        val all = accounts()
        if (all.isEmpty()) return
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return
        val newIndex = (index + direction).coerceIn(0, all.lastIndex)
        if (index == newIndex) return

        val moved = all.toMutableList()
        val item = moved.removeAt(index)
        moved.add(newIndex, item)
        val db = writableDatabase
        db.beginTransaction()
        try {
            moved.forEachIndexed { order, account ->
                db.update(
                    "accounts",
                    ContentValues().apply { put("sort_order", order) },
                    "id=?",
                    arrayOf(account.id.toString())
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun recordRouteSuccess(id: Long, latencyMs: Long) {
        val acc = account(id) ?: return
        val newScore = (acc.healthScore + 6).coerceIn(10, 100)
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("health_score", newScore)
                put("total_success", acc.totalSuccess + 1)
                put("last_latency_ms", latencyMs.coerceAtLeast(1L))
                put("cooldown_until", 0L)
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun recordRouteFailure(id: Long, cooldownMinutes: Int = 3, scorePenalty: Int = 18) {
        val acc = account(id) ?: return
        val newScore = (acc.healthScore - scorePenalty.coerceAtLeast(0)).coerceIn(5, 100)
        val cooldownTs = System.currentTimeMillis() + cooldownMinutes.coerceAtLeast(1) * 60_000L
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("health_score", newScore)
                put("total_errors", acc.totalErrors + 1)
                put("cooldown_until", cooldownTs)
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun clearAccountCooldown(id: Long) {
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("cooldown_until", 0L)
                put("health_score", 100)
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun incrementPrompt(id: Long) {
        val acc = account(id) ?: return
        val now = System.currentTimeMillis()
        val windowMs = acc.windowHours.coerceIn(1, 168) * 3_600_000L
        val windowExpired = acc.resetTs > 0L && now >= acc.resetTs
        val nextReset = if (acc.promptCount == 0 || acc.resetTs == 0L || windowExpired) now + windowMs else acc.resetTs
        val nextCount = if (windowExpired) 1 else acc.promptCount + 1
        val nextUsed = if (windowExpired) 0 else acc.tokensUsed
        val limitedNow = nextCount >= acc.maxMessages.coerceAtLeast(1)

        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("prompt_count", nextCount)
                put("tokens_used", nextUsed)
                put("reset_ts", nextReset)
                put("is_limited", if (limitedNow) 1 else 0)
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun recordTokenUsage(
        id: Long,
        deltaWeightedTokens: Int,
        modelName: String,
        effortLevel: String,
        threadContextTokens: Int,
        markLimited: Boolean = false
    ) {
        val acc = account(id) ?: return
        val now = System.currentTimeMillis()
        val windowMs = acc.windowHours.coerceIn(1, 168) * 3_600_000L
        val windowExpired = acc.resetTs > 0L && now >= acc.resetTs
        val nextResetTs = if (acc.resetTs == 0L || windowExpired) now + windowMs else acc.resetTs
        val budget = acc.tokensBudget.coerceAtLeast(5_000)
        val baseUsed = if (windowExpired) 0 else acc.tokensUsed
        val newUsed = if (markLimited) {
            budget
        } else {
            (baseUsed + deltaWeightedTokens.coerceAtLeast(0)).coerceAtMost(budget)
        }
        val limitedNow = markLimited || newUsed >= budget

        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                if (windowExpired) put("prompt_count", 0)
                put("tokens_used", newUsed)
                put("reset_ts", nextResetTs)
                put("detected_model", modelName.trim().ifBlank { acc.detectedModel })
                put("detected_effort", effortLevel.trim().ifBlank { acc.detectedEffort })
                put("thread_context_tokens", threadContextTokens.coerceAtLeast(0))
                put("is_limited", if (limitedNow) 1 else 0)
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun updateDetectedTelemetry(
        id: Long,
        modelName: String,
        effortLevel: String,
        threadContextTokens: Int
    ) {
        val acc = account(id) ?: return
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("detected_model", modelName.trim().ifBlank { acc.detectedModel })
                put("detected_effort", effortLevel.trim().ifBlank { acc.detectedEffort })
                put("thread_context_tokens", threadContextTokens.coerceAtLeast(0))
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun resetQuota(id: Long) {
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("prompt_count", 0)
                put("tokens_used", 0)
                put("thread_context_tokens", 0)
                put("reset_ts", 0L)
                put("is_limited", 0)
                put("cooldown_until", 0L)
                put("health_score", 100)
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun refreshExpiredLimits() {
        val now = System.currentTimeMillis()
        accounts().forEach { acc ->
            if (acc.resetTs > 0L && now >= acc.resetTs) {
                resetQuota(acc.id)
            } else if (acc.cooldownUntil > 0L && now >= acc.cooldownUntil) {
                writableDatabase.update(
                    "accounts",
                    ContentValues().apply { put("cooldown_until", 0L) },
                    "id=?",
                    arrayOf(acc.id.toString())
                )
            }
        }
    }

    fun setLimited(id: Long, limited: Boolean) {
        writableDatabase.update(
            "accounts",
            ContentValues().apply { put("is_limited", if (limited) 1 else 0) },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun updateLimit(id: Long, limit: Int) {
        writableDatabase.update(
            "accounts",
            ContentValues().apply { put("max_messages", limit.coerceAtLeast(1)) },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun updateWindowAndBudget(id: Long, windowHours: Int, tokensBudget: Int) {
        writableDatabase.update(
            "accounts",
            ContentValues().apply {
                put("window_hours", windowHours.coerceIn(1, 168))
                put("tokens_budget", tokensBudget.coerceAtLeast(5_000))
            },
            "id=?",
            arrayOf(id.toString())
        )
    }

    fun setting(key: String): String =
        readableDatabase.query("settings", arrayOf("value"), "key=?", arrayOf(key), null, null, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else ""
        }

    fun saveSetting(key: String, value: String) {
        writableDatabase.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun addUnifiedMessage(role: String, content: String, routedAccount: String): Long =
        writableDatabase.insert(
            "unified_messages",
            null,
            ContentValues().apply {
                put("role", role)
                put("content", content)
                put("routed_account", routedAccount)
                put("created_at", System.currentTimeMillis())
            }
        )

    fun unifiedMessages(limit: Int = 100): List<UnifiedMessage> {
        val safeLimit = limit.coerceIn(1, 1000)
        val result = mutableListOf<UnifiedMessage>()
        readableDatabase.query(
            "unified_messages",
            null,
            null,
            null,
            null,
            null,
            "created_at DESC, id DESC",
            safeLimit.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += UnifiedMessage(
                    id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                    role = cursor.getString(cursor.getColumnIndexOrThrow("role")),
                    content = cursor.getString(cursor.getColumnIndexOrThrow("content")),
                    routedAccount = cursor.getString(cursor.getColumnIndexOrThrow("routed_account")),
                    createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"))
                )
            }
        }
        return result.asReversed()
    }

    fun clearUnifiedMessages() {
        writableDatabase.delete("unified_messages", null, null)
    }

    fun routerStrategy(): String {
        val saved = setting("router_strategy")
        return if (saved in setOf(
                RouterStrategies.SELECTIVE,
                RouterStrategies.SMART_AUTO,
                RouterStrategies.AUTO_SWARM,
                RouterStrategies.ROUND_ROBIN,
                RouterStrategies.LEAST_USED,
                RouterStrategies.ARENA
            )
        ) {
            saved
        } else {
            RouterStrategies.SELECTIVE
        }
    }

    fun saveRouterStrategy(strategy: String) {
        saveSetting("router_strategy", strategy)
    }

    fun routerRrIndex(): Int = (setting("router_rr_index").toIntOrNull() ?: 0).coerceAtLeast(0)

    fun saveRouterRrIndex(index: Int) {
        saveSetting("router_rr_index", index.coerceAtLeast(0).toString())
    }

    fun addDownload(
        fileName: String,
        filePath: String,
        mimeType: String,
        sourceAccount: String,
        fileSize: Long,
        contentUri: String = ""
    ): Long = writableDatabase.insert(
        "vault_downloads",
        null,
        ContentValues().apply {
            put("file_name", fileName)
            put("file_path", filePath)
            put("mime_type", mimeType)
            put("source_account", sourceAccount)
            put("file_size", fileSize.coerceAtLeast(0L))
            put("created_at", System.currentTimeMillis())
            put("content_uri", contentUri)
        }
    )

    fun downloads(): List<VaultDownload> {
        val result = mutableListOf<VaultDownload>()
        readableDatabase.query("vault_downloads", null, null, null, null, null, "created_at DESC, id DESC").use { cursor ->
            while (cursor.moveToNext()) {
                result += cursor.toVaultDownload()
            }
        }
        return result
    }

    fun accountDownload(id: Long): VaultDownload? =
        readableDatabase.query("vault_downloads", null, "id=?", arrayOf(id.toString()), null, null, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.toVaultDownload() else null
        }

    fun deleteDownload(id: Long) {
        accountDownload(id)?.let { item ->
            runCatching {
                if (item.filePath.isNotBlank()) {
                    File(item.filePath).takeIf { it.exists() }?.delete()
                }
            }
        }
        writableDatabase.delete("vault_downloads", "id=?", arrayOf(id.toString()))
    }

    fun saveConversation(
        accountId: Long,
        accountLabel: String,
        title: String,
        snippet: String,
        url: String = ""
    ) {
        val safeTitle = title.trim().ifBlank { "Percakapan Baru" }.take(200)
        val safeSnippet = snippet.trim().take(500)
        val safeUrl = url.trim().take(500)
        val now = System.currentTimeMillis()
        val db = writableDatabase

        val existingId: Long? = if (safeUrl.isNotBlank()) {
            db.query(
                "account_conversations",
                arrayOf("id"),
                "account_id=? AND url=?",
                arrayOf(accountId.toString(), safeUrl),
                null,
                null,
                null
            ).use { if (it.moveToFirst()) it.getLong(0) else null }
        } else {
            db.query(
                "account_conversations",
                arrayOf("id"),
                "account_id=? AND lower(title)=?",
                arrayOf(accountId.toString(), safeTitle.lowercase(Locale.ROOT)),
                null,
                null,
                null
            ).use { if (it.moveToFirst()) it.getLong(0) else null }
        }

        val values = ContentValues().apply {
            put("account_id", accountId)
            put("account_label", accountLabel)
            put("title", safeTitle)
            put("snippet", safeSnippet)
            put("url", safeUrl)
            put("updated_at", now)
        }
        if (existingId != null) {
            db.update("account_conversations", values, "id=?", arrayOf(existingId.toString()))
        } else {
            db.insert("account_conversations", null, values)
        }
    }

    fun conversations(query: String = ""): List<AccountConversation> {
        val result = mutableListOf<AccountConversation>()
        val trimmed = query.trim().lowercase(Locale.ROOT)
        val selection = if (trimmed.isEmpty()) {
            null
        } else {
            "(lower(title) LIKE ? OR lower(snippet) LIKE ? OR lower(account_label) LIKE ?)"
        }
        val args = if (trimmed.isEmpty()) {
            null
        } else {
            val needle = "%$trimmed%"
            arrayOf(needle, needle, needle)
        }
        readableDatabase.query("account_conversations", null, selection, args, null, null, "updated_at DESC, id DESC").use { cursor ->
            while (cursor.moveToNext()) {
                val urlIndex = cursor.getColumnIndex("url")
                result += AccountConversation(
                    id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                    accountId = cursor.getLong(cursor.getColumnIndexOrThrow("account_id")),
                    accountLabel = cursor.getString(cursor.getColumnIndexOrThrow("account_label")),
                    title = cursor.getString(cursor.getColumnIndexOrThrow("title")),
                    snippet = cursor.getString(cursor.getColumnIndexOrThrow("snippet")),
                    url = if (urlIndex >= 0) cursor.getString(urlIndex) ?: "" else "",
                    updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                )
            }
        }
        return result
    }

    fun exportJson(
        selectedAccountIds: Set<Long>? = null,
        includeApiKey: Boolean = false
    ): JSONObject {
        val targetAccounts = if (selectedAccountIds != null) {
            accounts().filter { it.id in selectedAccountIds }
        } else {
            accounts()
        }

        return JSONObject().apply {
            put("app", "gpt-vault-hub")
            put("schema_version", 2)
            put("exported_at", System.currentTimeMillis())
            put("accounts", JSONArray().apply {
                targetAccounts.forEach { account ->
                    put(
                        JSONObject().apply {
                            put("label", account.label)
                            put("detected_email", account.detectedEmail)
                            put("cookies_json", sanitizeJsonString(account.cookiesJson))
                            put("local_storage_json", sanitizeJsonString(account.localStorageJson))
                            put("prompt_count", account.promptCount)
                            put("max_messages", account.maxMessages)
                            put("reset_ts", account.resetTs)
                            put("is_limited", account.isLimited)
                            put("tab_color", account.tabColor)
                            put("sort_order", account.sortOrder)
                            put("fingerprint_profile", account.fingerprintProfile)
                            put("health_score", account.healthScore)
                            put("total_success", account.totalSuccess)
                            put("total_errors", account.totalErrors)
                            put("last_latency_ms", account.lastLatencyMs)
                            put("cooldown_until", account.cooldownUntil)
                            put("tokens_used", account.tokensUsed)
                            put("tokens_budget", account.tokensBudget)
                            put("window_hours", account.windowHours)
                            put("detected_model", account.detectedModel)
                            put("detected_effort", account.detectedEffort)
                            put("thread_context_tokens", account.threadContextTokens)
                        }
                    )
                }
            })
            put("settings", JSONObject().apply {
                readableDatabase.query("settings", null, null, null, null, null, null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(0)
                        val value = cursor.getString(1)
                        if (!includeApiKey && (key == "ai_api_key" || key == "gemini_api_key")) {
                            continue
                        }
                        put(key, value)
                    }
                }
            })
        }
    }

    fun importJson(json: JSONObject, mergeMode: Boolean = false): Int {
        val accountsJson = json.optJSONArray("accounts")
            ?: throw IllegalArgumentException("Format JSON tidak memiliki array 'accounts'.")

        val pastel = ThemeManager.PASTEL_LIGHT_HEX
        val totalProfiles = DeviceProfiles.ALL.size
        val db = writableDatabase
        var importedCount = 0

        db.beginTransaction()
        try {
            val existingByEmail = mutableMapOf<String, Account>()
            val existingByLabel = mutableMapOf<String, Account>()
            var nextSortOrder = 0

            if (mergeMode) {
                val current = mutableListOf<Account>()
                db.query("accounts", null, null, null, null, null, "sort_order ASC, id ASC").use { c ->
                    while (c.moveToNext()) current += c.toAccount()
                }
                nextSortOrder = (current.maxOfOrNull { it.sortOrder } ?: -1) + 1
                current.forEach { acc ->
                    val emailKey = acc.detectedEmail.trim().lowercase(Locale.ROOT)
                    if (emailKey.isNotEmpty()) existingByEmail[emailKey] = acc
                    existingByLabel[acc.label.trim().lowercase(Locale.ROOT)] = acc
                }
            } else {
                db.delete("accounts", null, null)
            }

            for (i in 0 until accountsJson.length()) {
                val item = accountsJson.optJSONObject(i) ?: continue
                val label = item.optString("label", "").trim().ifBlank { "Akun ${i + 1}" }.take(80)
                val email = item.optString("detected_email", "").trim().take(120)
                val emailKey = email.lowercase(Locale.ROOT)
                val labelKey = label.lowercase(Locale.ROOT)

                val incomingCookies = readJsonFieldString(item, "cookies_json")
                val incomingStorage = readJsonFieldString(item, "local_storage_json")
                val tabColor = sanitizeColor(item.optString("tab_color", ""), pastel[i % pastel.size])
                val sortOrder = item.optInt("sort_order", i).coerceAtLeast(0)
                val fp = item.optInt("fingerprint_profile", i % totalProfiles).coerceIn(0, totalProfiles - 1)
                val promptCount = item.optInt("prompt_count", 0).coerceAtLeast(0)
                val maxMessages = item.optInt("max_messages", 40).coerceAtLeast(1)
                val resetTs = item.optLong("reset_ts", 0L).coerceAtLeast(0L)
                val isLimited = readBooleanField(item, "is_limited")
                val healthScore = item.optInt("health_score", 100).coerceIn(0, 100)
                val totalSuccess = item.optInt("total_success", 0).coerceAtLeast(0)
                val totalErrors = item.optInt("total_errors", 0).coerceAtLeast(0)
                val lastLatencyMs = item.optLong("last_latency_ms", 0L).coerceAtLeast(0L)
                val cooldownUntil = item.optLong("cooldown_until", 0L).coerceAtLeast(0L)
                val tokensUsed = item.optInt("tokens_used", 0).coerceAtLeast(0)
                val tokensBudget = item.optInt("tokens_budget", 60_000).coerceAtLeast(5_000)
                val windowHours = item.optInt("window_hours", 3).coerceIn(1, 168)
                val detectedModel = item.optString("detected_model", "GPT-4o").trim().ifBlank { "GPT-4o" }.take(60)
                val detectedEffort = item.optString("detected_effort", "Sedang").trim().ifBlank { "Sedang" }.take(40)
                val threadContextTokens = item.optInt("thread_context_tokens", 0).coerceAtLeast(0)

                val matchedExisting = if (mergeMode) {
                    (if (emailKey.isNotEmpty()) existingByEmail[emailKey] else null) ?: existingByLabel[labelKey]
                } else {
                    null
                }

                if (matchedExisting != null) {
                    val mergedCookies = if (incomingCookies.length > 2) incomingCookies else matchedExisting.cookiesJson
                    val mergedStorage = if (incomingStorage.length > 2) incomingStorage else matchedExisting.localStorageJson
                    val updateValues = ContentValues().apply {
                        put("label", label)
                        put("detected_email", email.ifBlank { matchedExisting.detectedEmail })
                        put("cookies_json", mergedCookies)
                        put("local_storage_json", mergedStorage)
                        put("prompt_count", promptCount)
                        put("max_messages", maxMessages)
                        put("reset_ts", resetTs)
                        put("is_limited", if (isLimited) 1 else 0)
                        put("tab_color", tabColor)
                        put("fingerprint_profile", fp)
                        put("health_score", healthScore)
                        put("total_success", totalSuccess)
                        put("total_errors", totalErrors)
                        put("last_latency_ms", lastLatencyMs)
                        put("cooldown_until", cooldownUntil)
                        put("tokens_used", tokensUsed)
                        put("tokens_budget", tokensBudget)
                        put("window_hours", windowHours)
                        put("detected_model", detectedModel)
                        put("detected_effort", detectedEffort)
                        put("thread_context_tokens", threadContextTokens)
                    }
                    db.update("accounts", updateValues, "id=?", arrayOf(matchedExisting.id.toString()))
                    val updatedRef = matchedExisting.copy(
                        label = label,
                        detectedEmail = email.ifBlank { matchedExisting.detectedEmail },
                        cookiesJson = mergedCookies,
                        localStorageJson = mergedStorage
                    )
                    if (emailKey.isNotEmpty()) existingByEmail[emailKey] = updatedRef
                    existingByLabel[labelKey] = updatedRef
                } else {
                    val resolvedSortOrder = if (mergeMode) nextSortOrder++ else sortOrder
                    val insertValues = ContentValues().apply {
                        put("label", label)
                        put("detected_email", email)
                        put("cookies_json", incomingCookies)
                        put("local_storage_json", incomingStorage)
                        put("prompt_count", promptCount)
                        put("max_messages", maxMessages)
                        put("reset_ts", resetTs)
                        put("is_limited", if (isLimited) 1 else 0)
                        put("tab_color", tabColor)
                        put("sort_order", resolvedSortOrder)
                        put("fingerprint_profile", fp)
                        put("health_score", healthScore)
                        put("total_success", totalSuccess)
                        put("total_errors", totalErrors)
                        put("last_latency_ms", lastLatencyMs)
                        put("cooldown_until", cooldownUntil)
                        put("tokens_used", tokensUsed)
                        put("tokens_budget", tokensBudget)
                        put("window_hours", windowHours)
                        put("detected_model", detectedModel)
                        put("detected_effort", detectedEffort)
                        put("thread_context_tokens", threadContextTokens)
                    }
                    val newId = db.insert("accounts", null, insertValues)
                    if (mergeMode && newId > 0L) {
                        val newAcc = Account(
                            id = newId,
                            label = label,
                            cookiesJson = incomingCookies,
                            localStorageJson = incomingStorage,
                            promptCount = promptCount,
                            maxMessages = maxMessages,
                            resetTs = resetTs,
                            isLimited = isLimited,
                            detectedEmail = email,
                            tabColor = tabColor,
                            sortOrder = resolvedSortOrder,
                            fingerprintProfile = fp,
                            healthScore = healthScore,
                            totalSuccess = totalSuccess,
                            totalErrors = totalErrors,
                            lastLatencyMs = lastLatencyMs,
                            cooldownUntil = cooldownUntil,
                            tokensUsed = tokensUsed,
                            tokensBudget = tokensBudget,
                            windowHours = windowHours,
                            detectedModel = detectedModel,
                            detectedEffort = detectedEffort,
                            threadContextTokens = threadContextTokens
                        )
                        if (emailKey.isNotEmpty()) existingByEmail[emailKey] = newAcc
                        existingByLabel[labelKey] = newAcc
                    }
                }
                importedCount++
            }

            val settingsJson = json.optJSONObject("settings")
            if (settingsJson != null) {
                val allowedKeys = defaultSettings.map { it.first }.toSet()
                val validStrategies = setOf(
                    RouterStrategies.SELECTIVE,
                    RouterStrategies.SMART_AUTO,
                    RouterStrategies.AUTO_SWARM,
                    RouterStrategies.ROUND_ROBIN,
                    RouterStrategies.LEAST_USED,
                    RouterStrategies.ARENA
                )
                val validThemes = setOf(
                    ThemeManager.MODE_SYSTEM,
                    ThemeManager.MODE_LIGHT,
                    ThemeManager.MODE_DARK
                )
                val validTokenizers = setOf("o200k_base", "cl100k_base")

                settingsJson.keys().forEach { key ->
                    if (key !in allowedKeys) return@forEach
                    val rawVal = settingsJson.optString(key, "")
                    if (key == "ai_api_key" && rawVal.isBlank()) return@forEach
                    val cleanVal = when (key) {
                        "router_strategy" -> if (rawVal in validStrategies) rawVal else RouterStrategies.SELECTIVE
                        "theme_mode" -> if (rawVal in validThemes) rawVal else ThemeManager.MODE_SYSTEM
                        "tokenizer_mode" -> if (rawVal in validTokenizers) rawVal else "o200k_base"
                        "default_limit" -> (rawVal.toIntOrNull() ?: 40).coerceAtLeast(1).toString()
                        "default_window_hours" -> (rawVal.toIntOrNull() ?: 3).coerceIn(1, 168).toString()
                        "default_token_budget" -> (rawVal.toIntOrNull() ?: 60_000).coerceAtLeast(5_000).toString()
                        "router_rr_index" -> (rawVal.toIntOrNull() ?: 0).coerceAtLeast(0).toString()
                        else -> rawVal
                    }
                    db.insertWithOnConflict(
                        "settings",
                        null,
                        ContentValues().apply {
                            put("key", key)
                            put("value", cleanVal)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        runCatching {
            val snapshot = exportJson(selectedAccountIds = null, includeApiKey = false).toString(2)
            PrivateSessionVault.write(context, snapshot)
        }

        return importedCount
    }

    private fun Cursor.toVaultDownload(): VaultDownload {
        val uriIdx = getColumnIndex("content_uri")
        return VaultDownload(
            id = getLong(getColumnIndexOrThrow("id")),
            fileName = getString(getColumnIndexOrThrow("file_name")),
            filePath = getString(getColumnIndexOrThrow("file_path")),
            mimeType = getString(getColumnIndexOrThrow("mime_type")),
            sourceAccount = getString(getColumnIndexOrThrow("source_account")),
            fileSize = getLong(getColumnIndexOrThrow("file_size")),
            createdAt = getLong(getColumnIndexOrThrow("created_at")),
            contentUri = if (uriIdx >= 0) getString(uriIdx) ?: "" else ""
        )
    }

    private fun Cursor.toAccount(): Account {
        val windowIdx = getColumnIndex("window_hours")
        return Account(
            id = getLong(getColumnIndexOrThrow("id")),
            label = getString(getColumnIndexOrThrow("label")),
            cookiesJson = getString(getColumnIndexOrThrow("cookies_json")),
            localStorageJson = getString(getColumnIndexOrThrow("local_storage_json")),
            promptCount = getInt(getColumnIndexOrThrow("prompt_count")),
            maxMessages = getInt(getColumnIndexOrThrow("max_messages")),
            resetTs = getLong(getColumnIndexOrThrow("reset_ts")),
            isLimited = getInt(getColumnIndexOrThrow("is_limited")) != 0,
            detectedEmail = getString(getColumnIndexOrThrow("detected_email")),
            tabColor = getString(getColumnIndexOrThrow("tab_color")),
            sortOrder = getInt(getColumnIndexOrThrow("sort_order")),
            fingerprintProfile = getInt(getColumnIndexOrThrow("fingerprint_profile")),
            healthScore = getInt(getColumnIndexOrThrow("health_score")),
            totalSuccess = getInt(getColumnIndexOrThrow("total_success")),
            totalErrors = getInt(getColumnIndexOrThrow("total_errors")),
            lastLatencyMs = getLong(getColumnIndexOrThrow("last_latency_ms")),
            cooldownUntil = getLong(getColumnIndexOrThrow("cooldown_until")),
            tokensUsed = getInt(getColumnIndexOrThrow("tokens_used")),
            tokensBudget = getInt(getColumnIndexOrThrow("tokens_budget")),
            windowHours = if (windowIdx >= 0) getInt(windowIdx).coerceIn(1, 168) else 3,
            detectedModel = getString(getColumnIndexOrThrow("detected_model")),
            detectedEffort = getString(getColumnIndexOrThrow("detected_effort")),
            threadContextTokens = getInt(getColumnIndexOrThrow("thread_context_tokens"))
        )
    }
}
