package com.gptvaulthub.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class SessionManager(private val db: AccountDbHelper, private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun hasValidSessionCookies(cookiesJson: String): Boolean {
        return parseCookies(cookiesJson).any { (origin, cookies) ->
            origin in AUTH_ORIGINS && cookies.any { (name, value) ->
                value.isNotBlank() && (isSessionToken(name) || name in OTHER_AUTH_NAMES)
            }
        }
    }

    fun captureSession(accountId: Long, localStorageJson: String) {
        // Saat pergantian akun, cookie jar berisi data setengah jadi: jangan disimpan.
        if (switching) return

        val manager = CookieManager.getInstance()
        manager.flush()

        val payload = JSONObject()
        TRACKED_ORIGINS.forEach { origin ->
            val cookies = parseCookieHeader(manager.getCookie(origin).orEmpty())
            if (cookies.isNotEmpty()) {
                payload.put(origin, cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }
        val captured = payload.toString()

        val existing = db.account(accountId)
        val oldCookies = existing?.cookiesJson.orEmpty()
        // Anti-logout: sesi tersimpan tidak boleh tertimpa hasil capture yang tidak login.
        val losesLogin = (hasValidSessionCookies(oldCookies) && !hasValidSessionCookies(captured)) ||
            (hasSessionToken(oldCookies) && !hasSessionToken(captured))

        val storage = if (localStorageJson.trim().startsWith("{")) {
            localStorageJson
        } else {
            existing?.localStorageJson ?: "{}"
        }

        db.saveSession(accountId, if (losesLogin) oldCookies else captured, storage)
        manager.flush()
    }

    fun switchAccount(
        previousAccountId: Long?,
        previousLocalStorage: String,
        target: Account,
        onReady: () -> Unit
    ) {
        runOnMain {
            if (previousAccountId != null) {
                runCatching { captureSession(previousAccountId, previousLocalStorage) }
            }
            val ticket = ++generation
            switching = true

            // Dibaca ulang setelah capture agar akun yang sama tidak memakai cookie lama.
            val cookiesJson = db.account(target.id)?.cookiesJson ?: target.cookiesJson

            removeCookiesGuarded { manager ->
                if (ticket != generation) return@removeCookiesGuarded
                runCatching { WebStorage.getInstance().deleteAllData() }
                runCatching { restoreCookies(manager, cookiesJson) }
                manager.flush()
                switching = false
                onReady()
            }
        }
    }

    fun clearAllWebCookies(onDone: () -> Unit = {}) {
        runOnMain {
            val ticket = ++generation
            switching = true
            removeCookiesGuarded { manager ->
                runCatching { WebStorage.getInstance().deleteAllData() }
                manager.flush()
                if (ticket == generation) switching = false
                onDone()
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post { block() }
    }

    private fun removeCookiesGuarded(next: (CookieManager) -> Unit) {
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        val done = AtomicBoolean(false)
        val finish = Runnable {
            if (done.compareAndSet(false, true)) next(manager)
        }
        mainHandler.postDelayed(finish, REMOVE_TIMEOUT_MS)
        manager.removeAllCookies {
            mainHandler.removeCallbacks(finish)
            mainHandler.post(finish)
        }
    }

    private fun restoreCookies(manager: CookieManager, cookiesJson: String) {
        parseCookies(cookiesJson).forEach { (origin, cookies) ->
            cookies.forEach { (name, value) ->
                // Cookie host-only: berlaku untuk __Host-, __Secure-, dan nama biasa.
                val httpOnly = if (isSessionToken(name)) "; HttpOnly" else ""
                manager.setCookie(origin, "$name=$value; Path=/; Secure; Max-Age=$MAX_AGE_SECONDS$httpOnly")
            }
        }
    }

    private fun hasSessionToken(cookiesJson: String): Boolean =
        parseCookies(cookiesJson).any { (origin, cookies) ->
            origin in AUTH_ORIGINS && cookies.keys.any { isSessionToken(it) }
        }

    private fun isSessionToken(name: String): Boolean =
        SESSION_TOKEN_NAMES.any { name == it || name.startsWith("$it.") }

    private fun parseCookieHeader(raw: String): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        raw.split(";").forEach { item ->
            val index = item.indexOf('=')
            if (index > 0) {
                val name = item.substring(0, index).trim()
                val value = item.substring(index + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) result[name] = value
            }
        }
        return result
    }

    /** Menerima format peta origin, string datar, JSON datar, dan format nested lama. */
    private fun parseCookies(cookiesJson: String): Map<String, Map<String, String>> {
        val result = LinkedHashMap<String, LinkedHashMap<String, String>>()
        val text = cookiesJson.trim()
        if (text.isEmpty() || text == "{}") return result

        fun bucket(origin: String) = result.getOrPut(origin) { LinkedHashMap() }

        fun readBucket(origin: String, value: Any?) {
            if (origin !in TRACKED_ORIGINS) return
            if (value is String) {
                bucket(origin).putAll(parseCookieHeader(value))
            } else if (value is JSONObject) {
                value.keys().forEach { name ->
                    val cookie = value.optJSONObject(name)?.optString("value") ?: value.optString(name)
                    if (cookie.isNotEmpty()) bucket(origin)[name] = cookie
                }
            }
        }

        if (!text.startsWith("{")) {
            bucket(PRIMARY_ORIGIN).putAll(parseCookieHeader(text))
            return result
        }

        val root = runCatching { JSONObject(text) }.getOrNull() ?: return result
        val domains = root.optJSONObject("domains")
        when {
            domains != null -> domains.keys().forEach { readBucket(it, domains.opt(it)) }
            root.keys().asSequence().any { it.startsWith("https://") } ->
                root.keys().forEach { readBucket(it, root.opt(it)) }
            else -> readBucket(PRIMARY_ORIGIN, root)
        }
        return result
    }

    companion object {
        private const val PRIMARY_ORIGIN = "https://chatgpt.com"
        private const val REMOVE_TIMEOUT_MS = 1200L
        private const val MAX_AGE_SECONDS = 2_592_000L

        private val TRACKED_ORIGINS = listOf(
            "https://chatgpt.com",
            "https://chat.openai.com",
            "https://auth.openai.com",
            "https://auth0.openai.com",
            "https://openai.com",
            "https://accounts.google.com"
        )
        private val AUTH_ORIGINS = TRACKED_ORIGINS.filter { it != "https://accounts.google.com" }.toSet()
        private val SESSION_TOKEN_NAMES = listOf(
            "__Secure-next-auth.session-token",
            "next-auth.session-token"
        )
        // csrf-token sengaja tidak dihitung: pengunjung yang belum login juga menerimanya.
        private val OTHER_AUTH_NAMES = setOf("oai-auth-session", "auth0", "session_token")

        // Cookie jar bersifat global per proses, jadi status pergantian juga global.
        @Volatile private var switching = false
        @Volatile private var generation = 0
    }
}
