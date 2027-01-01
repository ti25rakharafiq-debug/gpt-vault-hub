package com.gptvaulthub.app

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class VaultUi(val a: AppCompatActivity, val p: ThemeManager.Palette) {
    fun dp(v: Int) = ThemeManager.dp(a, v)
    fun column() = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    fun label(s: String, size: Float = 12f, color: Int = p.textSecondary) = TextView(a).apply {
        text = s
        textSize = size
        setTextColor(color)
        setPadding(0, dp(6), 0, dp(3))
    }
    fun title(s: String) = label(s, 14f, p.accent)
    fun button(s: String, on: Boolean = false, click: (Button) -> Unit) = Button(a).apply {
        text = s
        textSize = 12f
        isAllCaps = false
        ThemeManager.stylePill(this, if (on) p.accent else p.cardElevated, if (on) p.background else p.textPrimary, p.border)
        setOnClickListener { click(this) }
    }
    fun input(value: String, h: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(a).apply {
        inputType = type
        setText(value)
        hint = h
        textSize = 13f
        setTextColor(p.textPrimary)
        setHintTextColor(p.textSecondary)
    }
    fun toggle(s: String, checked: Boolean) = Switch(a).apply {
        text = s
        isChecked = checked
        setTextColor(p.textPrimary)
        setPadding(0, dp(6), 0, dp(6))
    }
    fun row(views: List<View>) = LinearLayout(a).apply {
        views.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
    }
    fun choices(items: List<Pair<String, String>>, current: String, pick: (String) -> Unit): LinearLayout {
        val buttons = mutableListOf<Button>()
        items.forEach { (key, name) ->
            buttons.add(button(name, key == current) { clicked ->
                buttons.forEach { ThemeManager.stylePill(it, p.cardElevated, p.textPrimary, p.border) }
                ThemeManager.stylePill(clicked, p.accent, p.background, p.accent)
                pick(key)
            })
        }
        return row(buttons)
    }
    fun show(heading: String, body: View, save: (() -> Boolean)? = null): AlertDialog {
        val shell = column().apply {
            background = ThemeManager.cardBg(p.surface, p.border, 22)
            addView(label(heading, 18f, p.textPrimary))
            addView(ScrollView(a).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val dialog = AlertDialog.Builder(a).setView(shell).create()
        val actions = mutableListOf<View>(button("Tutup") { dialog.dismiss() })
        if (save != null) actions.add(button("Simpan", true) { if (save()) dialog.dismiss() })
        shell.addView(row(actions))
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        return dialog
    }
    fun toast(s: String) = Toast.makeText(a, s, Toast.LENGTH_SHORT).show()
    fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(a).setMessage(message).setNegativeButton("Batal", null)
            .setPositiveButton("Ya") { _, _ -> yes() }.show()
    }
}

object SettingsAndAccountDialogs {
    private class Preset(val key: String, val name: String, val url: String, val model: String, val backup: String, val models: List<String>)

    private fun presets() = listOf(
        Preset("gemini", "Gemini", AiOrchestratorClient.DEFAULT_GEMINI_URL, AiOrchestratorClient.DEFAULT_GEMINI_PRIMARY, AiOrchestratorClient.DEFAULT_GEMINI_BACKUP, AiOrchestratorClient.GEMINI_PRESETS),
        Preset("groq", "Groq", AiOrchestratorClient.DEFAULT_GROQ_URL, AiOrchestratorClient.DEFAULT_GROQ_PRIMARY, AiOrchestratorClient.DEFAULT_GROQ_BACKUP, AiOrchestratorClient.GROQ_PRESETS),
        Preset("openai", "OpenAI", AiOrchestratorClient.DEFAULT_OPENAI_URL, AiOrchestratorClient.DEFAULT_OPENAI_PRIMARY, AiOrchestratorClient.DEFAULT_OPENAI_BACKUP, AiOrchestratorClient.OPENAI_PRESETS),
        Preset("openrouter", "OpenRouter", AiOrchestratorClient.DEFAULT_OPENROUTER_URL, AiOrchestratorClient.DEFAULT_OPENROUTER_PRIMARY, AiOrchestratorClient.DEFAULT_OPENROUTER_BACKUP, AiOrchestratorClient.OPENROUTER_PRESETS)
    )

    fun showSettingsDialog(activity: AppCompatActivity, db: AccountDbHelper, scope: CoroutineScope, onThemeChanged: () -> Unit, onDataChanged: () -> Unit, onLaunchRestoreSaf: () -> Unit) {
        val palette = ThemeManager.palette(activity, db)
        val ui = VaultUi(activity, palette)
        val box = ui.column()
        var dialog: AlertDialog? = null
        val number = InputType.TYPE_CLASS_NUMBER

        box.addView(ui.title("Tema & Tampilan"))
        box.addView(ui.choices(listOf(ThemeManager.MODE_LIGHT to "Terang", ThemeManager.MODE_DARK to "Gelap", ThemeManager.MODE_SYSTEM to "Ikut Sistem"), db.setting("theme_mode").ifBlank { ThemeManager.MODE_SYSTEM }) { mode ->
            db.saveSetting("theme_mode", mode)
            dialog?.dismiss()
            ThemeManager.applyMode(activity, mode)
            onThemeChanged()
        })

        box.addView(ui.title("Mesin AI Orchestrator"))
        val all = presets()
        var provider = db.setting("ai_provider").ifBlank { "gemini" }
        val start = all.firstOrNull { it.key == provider } ?: all[0]
        val savedUrl = db.setting("ai_base_url").trim()
        val url = ui.input(if (savedUrl.startsWith("http")) savedUrl else start.url, "Base URL")
        val hidden = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val key = ui.input(db.setting("ai_api_key"), "API key", hidden)
        val model = ui.input(db.setting("ai_model").ifBlank { start.model }, "Model utama")
        val backup = ui.input(db.setting("ai_backup_model").ifBlank { start.backup }, "Model cadangan")
        val chips = LinearLayout(activity)
        fun renderChips(preset: Preset) {
            chips.removeAllViews()
            preset.models.forEach { name -> chips.addView(ui.button(name) { model.setText(name) }) }
        }
        box.addView(ui.choices(all.map { it.key to it.name }, provider) { picked ->
            val preset = all.first { it.key == picked }
            provider = picked
            url.setText(preset.url)
            model.setText(preset.model)
            backup.setText(preset.backup)
            renderChips(preset)
        })
        renderChips(start)
        box.addView(url)
        box.addView(key)
        var visible = false
        box.addView(ui.row(listOf(
            ui.button("👁 Tampil") { b ->
                visible = !visible
                key.inputType = if (visible) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else hidden
                key.setSelection(key.text.length)
                b.text = if (visible) "🙈 Sembunyikan" else "👁 Tampil"
            },
            ui.button("Tempel") {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = clipboard.primaryClip
                if (clip != null && clip.itemCount > 0) key.setText(clip.getItemAt(0).coerceToText(activity).toString().trim())
            },
            ui.button("Hapus Key") {
                key.setText("")
                db.saveSetting("ai_api_key", "")
                ui.toast("API key dihapus.")
            }
        )))
        box.addView(HorizontalScrollView(activity).apply { addView(chips) })
        box.addView(model)
        box.addView(backup)
        val status = ui.label("")
        box.addView(ui.button("Tes Koneksi API") { b ->
            val secret = key.text.toString().trim()
            if (secret.isEmpty()) {
                status.text = "Isi API key dulu."
            } else {
                b.isEnabled = false
                status.setTextColor(palette.textSecondary)
                status.text = "Menguji koneksi..."
                scope.launch {
                    try {
                        val res = AiOrchestratorClient().testConnection(secret, model.text.toString().trim(), url.text.toString().trim(), backup.text.toString().trim())
                        status.setTextColor(if (res.ok) palette.success else palette.danger)
                        status.text = if (res.ok) "✓ ${res.usedModel} • ${res.latencyMs} ms" else "✕ ${res.errorDetail}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status.setTextColor(palette.danger)
                        status.text = "✕ ${e.message ?: "Koneksi gagal"}"
                    } finally {
                        b.isEnabled = true
                    }
                }
            }
        })
        box.addView(status)

        box.addView(ui.title("Token Meter & Kuota ChatGPT"))
        var tokenizer = db.setting("tokenizer_mode").ifBlank { GptTokenMeter.MODE_O200K }
        box.addView(ui.choices(listOf(GptTokenMeter.MODE_O200K to "o200k_base (GPT-4o/5/o3)", GptTokenMeter.MODE_CL100K to "cl100k_base (Legacy)"), tokenizer) { tokenizer = it })
        var hours = db.setting("default_window_hours").ifBlank { "3" }
        box.addView(ui.choices(listOf("3" to "3 Jam", "5" to "5 Jam", "24" to "24 Jam"), hours) { hours = it })
        val limit = ui.input(db.setting("default_limit").ifBlank { "45" }, "Batas pesan", number)
        val budget = ui.input(db.setting("default_token_budget").ifBlank { "60000" }, "Budget token", number)
        val hide = ui.toggle("Sembunyikan tab yang limit", db.setting("hide_limited_tabs") == "1")
        val handoff = ui.toggle("Context handoff antar akun", db.setting("context_handoff_enabled") == "1")
        listOf(ui.label("Batas pesan default"), limit, ui.label("Budget token default"), budget, hide, handoff).forEach { box.addView(it) }

        box.addView(ui.title("Backup & Restore JSON"))
        box.addView(ui.button("Export JSON (Semua / Per-Akun)") { BackupJsonManager.showBackupExportDialog(activity, db, palette) })
        box.addView(ui.button("Restore JSON dari Backup") {
            BackupJsonManager.showRestoreDialog(activity, db, palette, onLaunchRestoreSaf, {
                dialog?.dismiss()
                onDataChanged()
            })
        })
        box.addView(ui.title("Keamanan Aplikasi"))
        box.addView(ui.button("Kunci Aplikasi (PIN / Biometrik)") { showAppLockDialog(activity, db) })

        dialog = ui.show("Pengaturan", box) {
            listOf(
                "ai_provider" to provider,
                "ai_base_url" to url.text.toString().trim(),
                "ai_api_key" to key.text.toString().trim(),
                "ai_model" to model.text.toString().trim(),
                "ai_backup_model" to backup.text.toString().trim(),
                "tokenizer_mode" to tokenizer,
                "default_window_hours" to hours,
                "default_limit" to (limit.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 45).toString(),
                "default_token_budget" to (budget.text.toString().toIntOrNull()?.coerceAtLeast(1000) ?: 60000).toString(),
                "hide_limited_tabs" to if (hide.isChecked) "1" else "0",
                "context_handoff_enabled" to if (handoff.isChecked) "1" else "0"
            ).forEach { (name, value) -> db.saveSetting(name, value) }
            onDataChanged()
            true
        }
    }

    private fun accountForm(activity: AppCompatActivity, db: AccountDbHelper, account: Account?, done: (Long, Boolean) -> Unit) {
        val ui = VaultUi(activity, ThemeManager.palette(activity, db))
        val number = InputType.TYPE_CLASS_NUMBER
        val box = ui.column()
        val name = ui.input(account?.label ?: "Akun ${db.accounts().size + 1}", "Label akun")
        val limit = ui.input(account?.maxMessages?.toString() ?: db.setting("default_limit").ifBlank { "45" }, "Batas pesan", number)
        val budget = ui.input(account?.tokensBudget?.toString() ?: db.setting("default_token_budget").ifBlank { "60000" }, "Budget token", number)
        var hours = account?.windowHours ?: db.setting("default_window_hours").toIntOrNull() ?: 3
        val profiles = DeviceProfiles.ALL
        val initial = (account?.let { profiles.indexOf(DeviceProfiles.resolve(it)) } ?: (db.accounts().size % profiles.size)).coerceAtLeast(0)
        val preview = ui.label("").apply {
            background = ThemeManager.cardBg(ui.p.card, ui.p.border)
            setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        }
        fun describe(i: Int) {
            val f = profiles[i]
            preview.text = "GPU: ${f.webglRenderer}\nLayar: ${f.screenWidth}×${f.screenHeight} @${f.devicePixelRatio}\nUA: ${f.userAgent}"
        }
        val spinner = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, profiles.map { it.displayName })
            setSelection(initial)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = describe(position)
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        describe(initial)
        listOf(ui.label("Label"), name, ui.label("Batas pesan"), limit, ui.label("Budget token"), budget,
            ui.choices(listOf("3" to "3 Jam", "5" to "5 Jam", "24" to "24 Jam"), hours.toString()) { hours = it.toInt() },
            ui.label("Profil perangkat"), spinner, preview).forEach { box.addView(it) }
        ui.show(if (account == null) "Tambah Akun" else "Ubah Profil & Perangkat", box) {
            val title = name.text.toString().trim()
            if (title.isEmpty()) {
                ui.toast("Label wajib diisi.")
                false
            } else {
                val fp = spinner.selectedItemPosition
                val id = account?.id ?: db.addAccount(title, fp)
                db.updateAccountLabel(id, title)
                db.updateFingerprintProfile(id, fp)
                db.updateLimit(id, limit.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 45)
                db.updateWindowAndBudget(id, hours, budget.text.toString().toIntOrNull()?.coerceAtLeast(1000) ?: 60000)
                done(id, fp != initial)
                true
            }
        }
    }

    fun showAddAccountDialog(activity: AppCompatActivity, db: AccountDbHelper, onCreated: (Account) -> Unit) =
        accountForm(activity, db, null) { id, _ -> db.account(id)?.let(onCreated) }

    fun showEditAccountDialog(activity: AppCompatActivity, db: AccountDbHelper, account: Account, onUpdated: (Account, Boolean) -> Unit) =
        accountForm(activity, db, account) { id, changed -> db.account(id)?.let { onUpdated(it, changed) } }

    fun showAccountMenu(activity: AppCompatActivity, db: AccountDbHelper, account: Account, onEdit: () -> Unit, onExportSingle: () -> Unit, onSessionCleared: () -> Unit, onDeleted: () -> Unit, onRefresh: () -> Unit) {
        val ui = VaultUi(activity, ThemeManager.palette(activity, db))
        val box = ui.column()
        var dialog: AlertDialog? = null
        fun item(name: String, run: () -> Unit) = box.addView(ui.button(name) {
            dialog?.dismiss()
            run()
        })
        item("Ubah Profil & Perangkat", onEdit)
        item("Geser Kiri") { db.moveAccount(account.id, -1); onRefresh() }
        item("Geser Kanan") { db.moveAccount(account.id, 1); onRefresh() }
        item("Pilih Warna Pastel") { showColorDialog(activity, db, account, onRefresh) }
        item("Reset Kuota") {
            db.resetQuota(account.id)
            QuotaResetReceiver.cancel(activity, account.id)
            WebViewTelemetrySyncEngine.clearAccount(account.id)
            onRefresh()
        }
        item("Export JSON Akun Ini", onExportSingle)
        item("Hapus Sesi Lokal") {
            ui.confirm("Hapus sesi lokal ${account.label}?") {
                db.clearSession(account.id)
                onSessionCleared()
            }
        }
        item("Hapus Akun") {
            ui.confirm("Hapus permanen akun ${account.label}?") {
                QuotaResetReceiver.cancel(activity, account.id)
                WebViewTelemetrySyncEngine.clearAccount(account.id)
                db.deleteAccount(account.id)
                onDeleted()
            }
        }
        dialog = ui.show(account.label, box)
    }

    fun showColorDialog(activity: AppCompatActivity, db: AccountDbHelper, account: Account, onRefresh: () -> Unit) {
        val ui = VaultUi(activity, ThemeManager.palette(activity, db))
        val box = ui.column()
        var dialog: AlertDialog? = null
        ThemeManager.PASTEL_LIGHT_HEX.take(10).chunked(5).forEach { group ->
            box.addView(ui.row(group.map { hex ->
                FrameLayout(activity).apply {
                    addView(View(activity).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.parseColor(hex))
                            val selected = hex.equals(account.tabColor, true)
                            setStroke(ui.dp(if (selected) 3 else 1), if (selected) ui.p.textPrimary else ui.p.border)
                        }
                        contentDescription = "Warna $hex"
                        setOnClickListener {
                            db.setTabColor(account.id, hex)
                            dialog?.dismiss()
                            onRefresh()
                        }
                    }, FrameLayout.LayoutParams(ui.dp(44), ui.dp(44), android.view.Gravity.CENTER))
                }
            }))
        }
        dialog = ui.show("Warna Pastel", box)
    }

    fun showAppLockDialog(activity: AppCompatActivity, db: AccountDbHelper) {
        val ui = VaultUi(activity, ThemeManager.palette(activity, db))
        val box = ui.column()
        val pin = ui.input(db.setting("app_pin"), "PIN 4–6 digit", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val available = BiometricManager.from(activity).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        val bio = ui.toggle("Buka dengan biometrik", available && db.setting("biometric_enabled") == "1")
        bio.isEnabled = available
        box.addView(ui.label("Kosongkan PIN untuk menonaktifkan kunci."))
        box.addView(pin)
        box.addView(bio)
        if (!available) box.addView(ui.label("Biometrik belum tersedia di perangkat ini."))
        ui.show("Kunci Aplikasi", box) {
            val value = pin.text.toString()
            if (value.isNotEmpty() && !value.matches(Regex("[0-9]{4,6}"))) {
                ui.toast("PIN harus 4–6 digit.")
                false
            } else {
                db.saveSetting("app_pin", value)
                db.saveSetting("biometric_enabled", if (value.isNotEmpty() && bio.isChecked) "1" else "0")
                ui.toast(if (value.isEmpty()) "Kunci dinonaktifkan." else "Kunci disimpan.")
                true
            }
        }
    }
}
