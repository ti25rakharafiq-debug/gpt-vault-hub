package com.gptvaulthub.app

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object DownloadAndSearchDialogs {

    private fun dp(activity: AppCompatActivity, value: Int) = ThemeManager.dp(activity, value)

    private fun column(activity: AppCompatActivity, padding: Int = 0) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(activity, padding)
        setPadding(p, p, p, p)
    }

    private fun label(activity: AppCompatActivity, value: String, color: Int, size: Float = 13f) =
        TextView(activity).apply {
            text = value
            setTextColor(color)
            textSize = size
            setPadding(0, dp(activity, 3), 0, dp(activity, 3))
        }

    private fun pill(
        activity: AppCompatActivity, palette: ThemeManager.Palette, value: String, color: Int, action: () -> Unit
    ) = Button(activity).apply {
        text = value
        isAllCaps = false
        textSize = 12f
        ThemeManager.stylePill(this, palette.cardElevated, color, color)
        setOnClickListener { action() }
    }

    private fun checkbox(activity: AppCompatActivity, palette: ThemeManager.Palette, value: String) =
        CheckBox(activity).apply {
            text = value
            setTextColor(palette.textPrimary)
            buttonTintList = ColorStateList.valueOf(palette.accent)
        }

    private fun field(activity: AppCompatActivity, palette: ThemeManager.Palette, hintText: String) =
        EditText(activity).apply {
            hint = hintText
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            background = ThemeManager.cardBg(palette.card, palette.border)
            val p = dp(activity, 10)
            setPadding(p, p, p, p)
        }

    private fun watch(input: EditText, onChange: () -> Unit) {
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = onChange()
        })
    }

    fun showThemed(
        activity: AppCompatActivity,
        palette: ThemeManager.Palette,
        title: String,
        content: View,
        positive: String = "Tutup",
        negative: String? = null,
        onPositive: () -> Unit = {}
    ): AlertDialog {
        val heading = label(activity, title, palette.textPrimary, 18f).apply {
            setTypeface(typeface, Typeface.BOLD)
            val p = dp(activity, 16)
            setPadding(p, p, p, p / 2)
        }
        val builder = AlertDialog.Builder(activity)
            .setCustomTitle(heading)
            .setView(content)
            .setPositiveButton(positive) { _, _ -> onPositive() }
        if (negative != null) builder.setNegativeButton(negative, null)
        val dialog = builder.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(ThemeManager.cardBg(palette.surface, palette.border))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(palette.accent)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(palette.textSecondary)
        return dialog
    }

    fun showDownloadFolder(
        activity: AppCompatActivity,
        db: AccountDbHelper,
        scope: CoroutineScope,
        palette: ThemeManager.Palette,
        onChanged: () -> Unit
    ) {
        val root = column(activity, 12)
        root.addView(label(activity, "Lokasi: /storage/emulated/0/Download/ (tanpa subfolder)", palette.textSecondary, 12f))
        root.addView(pill(activity, palette, "Buka Download HP", palette.info) {
            PublicDownloadManager.openSystemDownloadsFolder(activity)
        })
        val selectAll = checkbox(activity, palette, "Pilih Semua (Select All)")
        root.addView(selectAll)
        val list = column(activity)
        val checked = mutableSetOf<Long>()
        var syncing = false

        fun refresh() {
            list.removeAllViews()
            val items = db.downloads()
            checked.retainAll(items.map { it.id }.toSet())
            syncing = true
            selectAll.isChecked = items.isNotEmpty() && checked.size == items.size
            syncing = false
            if (items.isEmpty()) list.addView(label(activity, "Belum ada file tersimpan.", palette.textSecondary))
            items.forEach { item ->
                val row = column(activity, 10)
                row.background = ThemeManager.cardBg(palette.card, palette.border)
                val check = checkbox(activity, palette, item.fileName)
                check.isChecked = item.id in checked
                check.setOnCheckedChangeListener { _, on ->
                    if (on) checked.add(item.id) else checked.remove(item.id)
                    syncing = true
                    selectAll.isChecked = checked.size == items.size
                    syncing = false
                }
                row.addView(check)
                val extension = item.fileName.substringAfterLast('.', "FILE").uppercase()
                val sizeKb = (item.fileSize / 1024).coerceAtLeast(1)
                row.addView(label(activity, "[$extension]  $sizeKb KB  •  ${item.sourceAccount}", palette.textSecondary, 11f))
                val actions = LinearLayout(activity)
                fun action(name: String, color: Int, run: () -> Unit) {
                    actions.addView(pill(activity, palette, name, color, run), LinearLayout.LayoutParams(0, dp(activity, 40), 1f).apply {
                        marginEnd = dp(activity, 6)
                    })
                }
                action("Buka", palette.accent) { PublicDownloadManager.openDownload(activity, item) }
                action("Bagikan", palette.success) { PublicDownloadManager.shareDownload(activity, item) }
                action("Hapus", palette.danger) {
                    val question = label(activity, "Hapus ${item.fileName}?", palette.textPrimary).apply {
                        val p = dp(activity, 20)
                        setPadding(p, p / 2, p, p / 2)
                    }
                    showThemed(activity, palette, "Hapus File", question, "Hapus", "Batal") {
                        PublicDownloadManager.deleteSavedFile(activity, db, item)
                        refresh()
                        onChanged()
                    }
                }
                row.addView(actions)
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 8) })
            }
        }

        selectAll.setOnCheckedChangeListener { _, on ->
            if (!syncing) {
                checked.clear()
                if (on) checked.addAll(db.downloads().map { it.id })
                refresh()
            }
        }

        lateinit var zipButton: Button
        zipButton = pill(activity, palette, "Gabung .ZIP", palette.accent) {
            val selected = db.downloads().filter { it.id in checked }
            if (selected.isEmpty()) {
                Toast.makeText(activity, "Centang minimal 1 file dulu.", Toast.LENGTH_SHORT).show()
            } else {
                zipButton.isEnabled = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { PublicDownloadManager.bundleToZipInDownloads(activity, db, selected) }.getOrNull()
                    }
                    zipButton.isEnabled = true
                    val message = if (result != null) "ZIP tersimpan: ${result.fileName}" else "Gagal membuat ZIP."
                    Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
                    refresh()
                    onChanged()
                }
            }
        }
        root.addView(zipButton)
        root.addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(-1, dp(activity, 360)))
        refresh()
        showThemed(activity, palette, "Folder Download", root)
    }

    fun showConversationSearch(
        activity: AppCompatActivity,
        db: AccountDbHelper,
        palette: ThemeManager.Palette,
        onOpenAccount: (Long, String) -> Unit
    ) {
        val root = column(activity, 12)
        val input = field(activity, palette, "Judul atau isi chat")
        val list = column(activity)
        root.addView(input)
        root.addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(-1, dp(activity, 380)))
        var dialog: AlertDialog? = null

        fun refresh() {
            list.removeAllViews()
            val results = db.conversations(input.text.toString().trim()).take(100)
            if (results.isEmpty()) list.addView(label(activity, "Tidak ada hasil.", palette.textSecondary))
            results.forEach { item ->
                val row = column(activity, 10)
                row.background = ThemeManager.cardBg(palette.card, palette.border)
                row.addView(label(activity, item.accountLabel, palette.accent, 11f))
                row.addView(label(activity, item.title.ifBlank { "(Tanpa judul)" }, palette.textPrimary, 14f))
                row.addView(label(activity, item.snippet, palette.textSecondary, 12f).apply { maxLines = 2 })
                row.setOnClickListener {
                    val url = when {
                        item.url.startsWith("https://chatgpt.com/") -> item.url
                        item.url.startsWith("/c/") -> ChatGptDomScripts.BASE_URL + item.url
                        else -> ChatGptDomScripts.NEW_CHAT_URL
                    }
                    dialog?.dismiss()
                    onOpenAccount(item.accountId, url)
                }
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 8) })
            }
        }

        watch(input) { refresh() }
        refresh()
        dialog = showThemed(activity, palette, "Cari Chat Cross-Account", root)
    }

    fun showTokenLabDialog(activity: AppCompatActivity, db: AccountDbHelper, palette: ThemeManager.Palette) {
        val root = column(activity, 14)
        val input = field(activity, palette, "Tulis atau tempel teks di sini").apply {
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP
        }
        root.addView(input)

        val mode = Switch(activity).apply {
            setTextColor(palette.textPrimary)
            isChecked = db.setting("tokenizer_mode") == GptTokenMeter.MODE_CL100K
        }
        root.addView(mode)

        val efforts = listOf("Ringan", "Sedang", "Tinggi", "Ekstrem")
        val adapter = object : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, efforts) {
            private fun paint(view: View): View {
                (view as? TextView)?.setTextColor(palette.textPrimary)
                view.setBackgroundColor(palette.card)
                return view
            }
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                paint(super.getView(position, convertView, parent))
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                paint(super.getDropDownView(position, convertView, parent))
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val spinner = Spinner(activity)
        spinner.adapter = adapter
        spinner.setSelection(1)

        val output = column(activity)

        fun analyze() {
            val selectedMode = if (mode.isChecked) GptTokenMeter.MODE_CL100K else GptTokenMeter.MODE_O200K
            mode.text = "Tokenizer: $selectedMode"
            val effort = efforts[spinner.selectedItemPosition.coerceIn(0, efforts.lastIndex)]
            val result = GptTokenMeter.analyzeText(input.text.toString(), selectedMode, effort)
            output.removeAllViews()
            output.addView(label(activity, "Total: ${result.totalTokens} token", palette.textPrimary, 20f))
            output.addView(label(activity, "Karakter/token: ${"%.2f".format(result.charsPerToken)}", palette.textSecondary))
            output.addView(label(activity, "Profil bahasa: ${result.detectedLangProfile}", palette.textSecondary))
            val rows = listOf(
                "Indonesia" to result.indonesianTokens,
                "Inggris" to result.englishTokens,
                "Kode" to result.codeTokens,
                "Angka" to result.numberTokens,
                "Emoji/Simbol" to result.emojiSymbolTokens,
                "Estimasi Reasoning" to result.estimatedReasoningTokens
            )
            val highest = rows.maxOf { it.second }.coerceAtLeast(1)
            rows.forEach { (name, count) ->
                output.addView(label(activity, "$name: $count", palette.textPrimary, 12f))
                output.addView(ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = highest
                    progress = count
                    progressTintList = ColorStateList.valueOf(palette.accent)
                    progressBackgroundTintList = ColorStateList.valueOf(palette.border)
                }, LinearLayout.LayoutParams(-1, dp(activity, 8)))
            }
            output.addView(label(activity, "Contoh potongan subword (perkiraan):", palette.textPrimary))
            output.addView(label(activity, result.sampleChunks.joinToString("  |  "), palette.textSecondary).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }

        val handler = Handler(Looper.getMainLooper())
        val task = Runnable { analyze() }

        val samples = LinearLayout(activity)
        listOf(
            "Contoh ID" to "Saya sedang mempelajari bagaimana kecerdasan buatan memahami kalimat berbahasa Indonesia.",
            "Contoh EN" to "I am learning how artificial intelligence understands sentences written in English.",
            "Contoh Kode" to "fun main() {\n    val total = (1..10).sum()\n    println(\"Total: \$total\")\n}"
        ).forEach { (name, sample) ->
            samples.addView(pill(activity, palette, name, palette.accent) { input.setText(sample) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(activity, 4) })
        }
        root.addView(spinner)
        root.addView(samples)
        root.addView(output)

        watch(input) {
            handler.removeCallbacks(task)
            handler.postDelayed(task, 150L)
        }
        mode.setOnCheckedChangeListener { _, _ -> analyze() }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = analyze()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        analyze()
        val dialog = showThemed(activity, palette, "GPT Token Lab Inspector", ScrollView(activity).apply { addView(root) })
        dialog.setOnDismissListener { handler.removeCallbacks(task) }
    }
}
