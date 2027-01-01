package com.gptvaulthub.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BackupJsonManager {

    private const val MAX_BACKUP_BYTES = 20 * 1024 * 1024
    private const val STORAGE_REQUEST_CODE = 4909
    private const val INVALID_FORMAT = "Format JSON tidak valid"

    /**
     * Mode restore terakhir yang dipilih di dialog. Baca nilai ini saat hasil SAF picker
     * diterima, lalu teruskan ke importFromUri(..., mergeMode).
     */
    @Volatile
    var safPickerMergeMode: Boolean = true
        private set

    // ---------------------------------------------------------------- Export

    fun showBackupExportDialog(
        activity: AppCompatActivity,
        db: AccountDbHelper,
        palette: ThemeManager.Palette,
        onSaved: () -> Unit = {}
    ) {
        val accounts = db.accounts()
        if (accounts.isEmpty()) {
            toast(activity, "Belum ada akun untuk di-backup.")
            return
        }
        val sessions = SessionManager(db, activity)
        val root = column(activity)
        root.addView(title(activity, palette, "Backup JSON Manual"))

        val modeGroup = RadioGroup(activity)
        val allButton = radio(activity, palette, "Semua Akun sekaligus (${accounts.size})")
        val pickButton = radio(activity, palette, "Pilih Per-Akun")
        modeGroup.addView(allButton)
        modeGroup.addView(pickButton)
        modeGroup.check(allButton.id)
        root.addView(modeGroup)

        val accountList = column(activity, 8)
        accountList.visibility = View.GONE
        val checks = accounts.map { account ->
            val hasCookie = runCatching { sessions.hasValidSessionCookies(account.cookiesJson) }.getOrDefault(false)
            val status = if (hasCookie) "● cookie aktif" else "○ tanpa cookie"
            val box = checkBox(activity, palette, "${account.label}  ($status)")
            accountList.addView(box)
            account to box
        }
        root.addView(accountList)
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            accountList.visibility = if (checkedId == pickButton.id) View.VISIBLE else View.GONE
        }

        val apiKeyBox = checkBox(activity, palette, "Sertakan API Key?")
        apiKeyBox.isChecked = false
        root.addView(apiKeyBox)

        val warning = label(
            activity,
            "Peringatan: file backup berisi cookie sesi login. Siapa pun yang memegang file ini " +
                "bisa masuk ke akun Anda. Jangan dibagikan, dan hapus bila sudah tidak dipakai.",
            palette.warning,
            12f
        )
        root.addView(warning)

        val dialog = buildDialog(activity, root)
        val saveButton = button(activity, palette, "Simpan JSON ke /Download/", true)
        val cancelButton = button(activity, palette, "Batal", false)
        root.addView(saveButton)
        root.addView(cancelButton)
        cancelButton.setOnClickListener { dialog.dismiss() }
        saveButton.setOnClickListener {
            val pickMode = modeGroup.checkedRadioButtonId == pickButton.id
            val chosen = if (pickMode) checks.filter { it.second.isChecked }.map { it.first } else accounts
            if (chosen.isEmpty()) {
                toast(activity, "Pilih minimal satu akun.")
                return@setOnClickListener
            }
            if (PublicDownloadManager.needsLegacyStoragePermission() &&
                activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                activity.requestPermissions(
                    arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), STORAGE_REQUEST_CODE
                )
                toast(activity, "Izinkan penyimpanan, lalu tekan Simpan lagi.")
                return@setOnClickListener
            }
            val selectedIds: Set<Long>? = if (pickMode) chosen.map { it.id }.toSet() else null
            val fileLabel = when {
                !pickMode -> "all"
                chosen.size == 1 -> chosen.first().label
                else -> "${chosen.size}-akun"
            }
            val includeApiKey = apiKeyBox.isChecked
            saveButton.isEnabled = false
            Thread {
                val result = runCatching {
                    exportAccountsToPublicDownloads(activity, db, selectedIds, includeApiKey, fileLabel)
                }.getOrNull()
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (result != null) {
                        dialog.dismiss()
                        onSaved()
                    } else {
                        saveButton.isEnabled = true
                        toast(activity, "Backup gagal.")
                    }
                }
            }.start()
        }
        showStyled(dialog, palette)
    }

    fun exportAccountsToPublicDownloads(
        context: Context,
        db: AccountDbHelper,
        selectedIds: Set<Long>?,
        includeApiKey: Boolean,
        fileLabel: String = "all"
    ): VaultDownload? {
        val json = db.exportJson(selectedIds, includeApiKey).toString(2)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeLabel = fileLabel.replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_').take(24).ifBlank { "akun" }
        val name = if (fileLabel == "all") {
            "gpt-vault-backup-all-$stamp.json"
        } else {
            "gpt-vault-$safeLabel-$stamp.json"
        }
        return PublicDownloadManager.saveVerifiedBytes(
            context = context,
            db = db,
            bytes = json.toByteArray(Charsets.UTF_8),
            rawFileName = name,
            rawMimeType = "application/json",
            accountLabel = "Backup",
            forceNoDedup = true
        )
    }

    // ---------------------------------------------------------------- Restore

    fun showRestoreDialog(
        activity: AppCompatActivity,
        db: AccountDbHelper,
        palette: ThemeManager.Palette,
        onLaunchSafPicker: () -> Unit,
        onRestored: () -> Unit
    ) {
        val root = column(activity)
        root.addView(title(activity, palette, "Restore JSON"))

        val modeGroup = RadioGroup(activity)
        val mergeButton = radio(activity, palette, "Gabung (Merge — pertahankan akun lama)")
        val replaceButton = radio(activity, palette, "Timpa Semua (Replace)")
        modeGroup.addView(mergeButton)
        modeGroup.addView(replaceButton)
        modeGroup.check(mergeButton.id)
        safPickerMergeMode = true
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            safPickerMergeMode = checkedId == mergeButton.id
        }
        root.addView(modeGroup)

        val dialog = buildDialog(activity, root)
        val files = PublicDownloadManager.listBackupJsonFilesInDownloads(activity)
        val heading = if (files.isEmpty()) {
            "Tidak ada backup yang terdeteksi otomatis. Backup dari instalasi lama atau HP lain " +
                "perlu dipilih lewat File Manager."
        } else {
            "Backup di folder Download (ketuk untuk restore):"
        }
        root.addView(label(activity, heading, palette.textSecondary, 13f))

        files.take(30).forEach { (name, uri) ->
            val item = button(activity, palette, name, false)
            item.setOnClickListener {
                val merge = safPickerMergeMode
                val run = {
                    dialog.dismiss()
                    runImport(activity, db, uri, merge, onRestored)
                }
                if (merge) {
                    run()
                } else {
                    AlertDialog.Builder(activity)
                        .setTitle("Timpa semua akun?")
                        .setMessage("Akun yang ada sekarang akan diganti dengan isi $name.")
                        .setPositiveButton("Timpa") { _, _ -> run() }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            }
            root.addView(item)
        }

        val pickerButton = button(activity, palette, "Pilih File JSON Lain (File Manager)", true)
        pickerButton.setOnClickListener {
            dialog.dismiss()
            onLaunchSafPicker()
        }
        root.addView(pickerButton)
        val cancelButton = button(activity, palette, "Batal", false)
        cancelButton.setOnClickListener { dialog.dismiss() }
        root.addView(cancelButton)
        showStyled(dialog, palette)
    }

    private fun runImport(
        activity: AppCompatActivity,
        db: AccountDbHelper,
        uri: Uri,
        mergeMode: Boolean,
        onRestored: () -> Unit
    ) {
        Thread {
            val result = importFromUri(activity, db, uri, mergeMode)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.fold(
                    onSuccess = { count ->
                        toast(activity, "$count akun dipulihkan.")
                        onRestored()
                    },
                    onFailure = { error -> toast(activity, error.message ?: "Restore gagal.") }
                )
            }
        }.start()
    }

    fun importFromUri(context: Context, db: AccountDbHelper, uri: Uri, mergeMode: Boolean): Result<Int> {
        val raw = try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return Result.failure(Exception("File backup tidak bisa dibuka."))
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_BACKUP_BYTES) {
                        return Result.failure(Exception("$INVALID_FORMAT: file terlalu besar."))
                    }
                }
                out.toString("UTF-8")
            }
        } catch (_: Throwable) {
            return Result.failure(Exception("File backup tidak bisa dibaca."))
        }
        return importFromJsonString(db, raw, mergeMode)
    }

    fun importFromJsonString(db: AccountDbHelper, rawJson: String, mergeMode: Boolean): Result<Int> {
        val json = try {
            parseBackup(rawJson)
        } catch (_: Throwable) {
            return Result.failure(Exception("$INVALID_FORMAT: bukan backup GPT Vault Hub."))
        }
        return try {
            Result.success(db.importJson(json, mergeMode))
        } catch (_: Throwable) {
            Result.failure(Exception("Restore gagal saat menulis ke database."))
        }
    }

    private fun parseBackup(rawJson: String): JSONObject {
        val text = rawJson.removePrefix("\uFEFF").trim()
        val parsed = JSONTokener(text).nextValue() as? JSONObject ?: throw JSONException("Bukan objek")
        val accounts = parsed.optJSONArray("accounts") ?: throw JSONException("Tanpa daftar akun")
        // Daftar kosong ditolak agar mode Replace tidak menghapus semua akun.
        if (accounts.length() == 0) throw JSONException("Daftar akun kosong")
        for (index in 0 until accounts.length()) {
            if (accounts.optJSONObject(index) == null) throw JSONException("Akun rusak")
        }
        return parsed
    }

    // ---------------------------------------------------------------- Snapshot privat

    fun promptRestorePrivateSnapshotIfNeeded(
        activity: AppCompatActivity,
        db: AccountDbHelper,
        @Suppress("UNUSED_PARAMETER") sessions: SessionManager,
        onDone: () -> Unit
    ) {
        val isEmpty = runCatching { db.accounts().isEmpty() }.getOrDefault(false)
        val snapshot = if (isEmpty) runCatching { PrivateSessionVault.read(activity) }.getOrNull() else null
        if (snapshot.isNullOrBlank() || runCatching { parseBackup(snapshot) }.isFailure) {
            onDone()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Pulihkan sesi?")
            .setMessage("Database kosong, tetapi ada snapshot privat aplikasi. Pulihkan sekarang?")
            .setCancelable(false)
            .setPositiveButton("Pulihkan") { _, _ ->
                importFromJsonString(db, snapshot, false).fold(
                    onSuccess = { toast(activity, "$it akun dipulihkan.") },
                    onFailure = { toast(activity, it.message ?: "Restore gagal.") }
                )
                onDone()
            }
            .setNegativeButton("Lewati") { _, _ -> onDone() }
            .show()
    }

    // ---------------------------------------------------------------- Komponen UI

    private fun column(context: Context, paddingDp: Int = 18): LinearLayout {
        val layout = LinearLayout(context)
        layout.orientation = LinearLayout.VERTICAL
        val pad = ThemeManager.dp(context, paddingDp)
        layout.setPadding(pad, pad, pad, pad)
        return layout
    }

    private fun label(context: Context, value: String, color: Int, sizeSp: Float): TextView {
        val view = TextView(context)
        view.text = value
        view.setTextColor(color)
        view.textSize = sizeSp
        val pad = ThemeManager.dp(context, 6)
        view.setPadding(0, pad, 0, pad)
        return view
    }

    private fun title(context: Context, palette: ThemeManager.Palette, value: String): TextView =
        label(context, value, palette.textPrimary, 18f)

    private fun tint(view: CompoundButton, palette: ThemeManager.Palette) {
        view.setTextColor(palette.textPrimary)
        view.buttonTintList = ColorStateList.valueOf(palette.accent)
    }

    private fun radio(context: Context, palette: ThemeManager.Palette, value: String): RadioButton {
        val view = RadioButton(context)
        view.id = View.generateViewId()
        view.text = value
        tint(view, palette)
        return view
    }

    private fun checkBox(context: Context, palette: ThemeManager.Palette, value: String): CheckBox {
        val view = CheckBox(context)
        view.text = value
        tint(view, palette)
        return view
    }

    private fun button(context: Context, palette: ThemeManager.Palette, value: String, primary: Boolean): Button {
        val view = Button(context)
        view.text = value
        view.isAllCaps = false
        val fill = if (primary) palette.accentSoft else palette.card
        ThemeManager.stylePill(view, fill, palette.textPrimary, palette.border)
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = ThemeManager.dp(context, 8)
        view.layoutParams = params
        return view
    }

    private fun buildDialog(activity: AppCompatActivity, content: LinearLayout): AlertDialog {
        val scroll = ScrollView(activity)
        scroll.addView(content)
        return AlertDialog.Builder(activity).setView(scroll).create()
    }

    private fun showStyled(dialog: AlertDialog, palette: ThemeManager.Palette) {
        dialog.show()
        dialog.window?.setBackgroundDrawable(
            ThemeManager.cardBg(palette.surface, palette.border, 18)
        )
    }

    private fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
