package com.gptvaulthub.app

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

object QuickSwitcherAndGuideDialogs {
    fun showQuickSwitcherGlassSheet(activity: AppCompatActivity, db: AccountDbHelper, activeAccountId: Long?, routerActive: Boolean, liveStateProvider: (Long) -> AccountLiveState, onSelectAccount: (Account) -> Unit, onOpenRouter: () -> Unit, onOpenDownloads: () -> Unit, onOpenTokenLab: () -> Unit, onOpenGuide: () -> Unit, onOpenFaq: () -> Unit, onToggleTheme: () -> Unit) {
        val palette = ThemeManager.palette(activity, db)
        val ui = VaultUi(activity, palette)
        val box = ui.column()
        var dialog: AlertDialog? = null
        fun action(name: String, on: Boolean = false, run: () -> Unit) = ui.button(name, on) {
            dialog?.dismiss()
            run()
        }
        db.refreshExpiredLimits()
        val accounts = db.accounts()
        if (accounts.isEmpty()) box.addView(ui.label("Belum ada akun."))
        accounts.forEachIndexed { index, account ->
            val snap = GptTokenMeter.snapshot(account)
            val state = if (account.isLimited) AccountLiveState.LIMITED else liveStateProvider(account.id)
            val (status, color) = when (state) {
                AccountLiveState.READY -> "Siap" to palette.success
                AccountLiveState.PROCESSING -> "Proses" to palette.warning
                AccountLiveState.DONE -> "Selesai" to palette.info
                AccountLiveState.LIMITED -> "Limit" to palette.danger
            }
            val (fill, ink, stroke) = ThemeManager.resolveTabColors(account.tabColor, palette.isDark)
            val card = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
                background = ThemeManager.cardBg(palette.card, if (account.id == activeAccountId) palette.accent else palette.glassStroke, 18, if (account.id == activeAccountId) 2 else 1)
                setOnClickListener {
                    dialog?.dismiss()
                    onSelectAccount(account)
                }
            }
            card.addView(ui.label((index + 1).toString().padStart(2, '0'), 15f, ink).apply {
                gravity = Gravity.CENTER
                background = ThemeManager.cardBg(fill, stroke, 12)
            }, LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
            val info = ui.column().apply { setPadding(ui.dp(10), 0, 0, 0) }
            info.addView(ui.label(account.label, 14f, palette.textPrimary))
            info.addView(ui.label(account.detectedEmail.ifBlank { DeviceProfiles.resolve(account).displayName }, 11f))
            info.addView(ui.label("$status • terpakai ${snap.usagePercent}% • sisa ${(100 - snap.usagePercent).coerceIn(0, 100)}%", 11f, color))
            card.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, ui.dp(4), 0, ui.dp(4)) })
        }
        box.addView(ui.row(listOf(action("Router AI", routerActive, onOpenRouter), action("Download", run = onOpenDownloads), action("Token Lab", run = onOpenTokenLab))))
        box.addView(ui.row(listOf(action("Panduan", run = onOpenGuide), action("FAQ", run = onOpenFaq), action(if (palette.isDark) "☀️ Tema" else "🌙 Tema", run = onToggleTheme))))
        val shown = ui.show("Quick Switcher", box)
        dialog = shown
        shown.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(-1, (activity.resources.displayMetrics.heightPixels * 0.82).toInt())
            setBackgroundDrawable(GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(palette.glassStart, palette.glassEnd)).apply {
                cornerRadius = ui.dp(28).toFloat()
                setStroke(ui.dp(1), palette.glassStroke)
            })
        }
        (box.parent.parent as? LinearLayout)?.background = null
    }

    fun showModeGuideDialog(activity: AppCompatActivity, db: AccountDbHelper, onActivateRouter: () -> Unit) {
        val ui = VaultUi(activity, ThemeManager.palette(activity, db))
        val box = ui.column()
        var dialog: AlertDialog? = null
        listOf(
            "Orkestrator Selektif" to "Pilih sendiri akun yang dipakai; tugas dibagi hanya ke akun terpilih.",
            "Smart Auto" to "Router memilih akun yang paling layak dari kuota dan kondisinya.",
            "Muter Otomatis" to "Menjalankan tugas berkeliling ke banyak akun (swarm).",
            "Bergantian" to "Giliran akun satu per satu (round robin).",
            "Kuota Longgar" to "Mendahulukan akun yang pemakaiannya paling sedikit.",
            "Arena" to "Prompt yang sama diuji di beberapa akun untuk dibandingkan.",
            "Jaga sesi ChatGPT" to "Jangan logout dari web tanpa perlu. Hapus Sesi Lokal berarti harus login ulang.",
            "Backup JSON manual" to "Export lewat Pengaturan; file masuk ke folder Download. Bisa berisi data sesi, jadi jangan dibagikan. API key tidak ikut secara default.",
            "Membaca GptTokenMeter" to "Angka token o200k_base adalah estimasi lokal, bukan kuota resmi ChatGPT. Persen naik sesuai bobot model dan effort."
        ).forEach { (name, detail) ->
            val card = ui.column().apply { background = ThemeManager.cardBg(ui.p.card, ui.p.border) }
            card.addView(ui.label(name, 14f, ui.p.textPrimary))
            card.addView(ui.label(detail))
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, ui.dp(4), 0, ui.dp(4)) })
        }
        box.addView(ui.button("Aktifkan Router AI Sekarang", true) {
            dialog?.dismiss()
            onActivateRouter()
        })
        dialog = ui.show("Panduan Mode Router", box)
    }
}
