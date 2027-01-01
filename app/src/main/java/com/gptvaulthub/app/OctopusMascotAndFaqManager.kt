package com.gptvaulthub.app

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.TimeZone

class OctopusMascotAndFaqManager(
    private val activity: AppCompatActivity,
    private val db: AccountDbHelper,
    private val scope: CoroutineScope
) {
    private val aiClient = AiOrchestratorClient()
    private val handler = Handler(Looper.getMainLooper())
    private var overlayRef: FrameLayout? = null
    private var rootRef: FrameLayout? = null
    private var shellRef: View? = null
    private var dismissTask: Runnable? = null
    private var greetingGeneration = 0

    private data class Faq(val category: String, val question: String, val answer: String)

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), activity.resources.displayMetrics
    ).toInt()

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun greetingText(): String {
        val hour = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta")).get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 4..10 -> "Selamat pagi!"
            in 11..14 -> "Selamat siang!"
            in 15..17 -> "Selamat sore!"
            else -> "Selamat malam!"
        }
    }

    private fun readinessText(): String = runCatching {
        val sessions = SessionManager(db, activity)
        val accounts = db.accounts()
        val ready = accounts.count { !it.isLimited && sessions.hasValidSessionCookies(it.cookiesJson) }
        if (accounts.isEmpty()) "Belum ada akun. Tambahkan akun pertamamu."
        else "$ready dari ${accounts.size} akun siap dipakai."
    }.getOrDefault("Status akun belum bisa dibaca.")

    fun scheduleFreshLaunchGreeting(root: FrameLayout, shell: View, orbView: View?) {
        clearBlurAndOverlaySafely()
        val generation = greetingGeneration

        root.post {
            if (generation != greetingGeneration || activity.isFinishing || activity.isDestroyed) return@post
            val palette = ThemeManager.palette(activity, db)
            rootRef = root
            shellRef = shell

            var blurred = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurred = runCatching {
                    shell.setRenderEffect(RenderEffect.createBlurEffect(18f, 18f, Shader.TileMode.CLAMP))
                }.isSuccess
            }

            val overlay = FrameLayout(activity).apply {
                elevation = dp(24).toFloat()
                isClickable = true
                isFocusable = true
                setBackgroundColor(Color.parseColor(if (blurred) "#66050811" else "#D9050811"))
                alpha = 0f
            }

            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(22), dp(20), dp(22), dp(20))
                background = ThemeManager.cardBg(palette.card, palette.accent, 24)
            }
            val mascot = OctopusMascotOrbView(activity).apply { setPalette(palette) }
            card.addView(mascot, LinearLayout.LayoutParams(dp(148), dp(148)))

            val lines = listOf(
                label(greetingText(), 20f, palette.textPrimary, true),
                label("Gurita Chibi menjaga GPT Vault Hub-mu.", 13f, palette.textSecondary),
                label(readinessText(), 13f, palette.accent, true),
                label("Ketuk di mana saja untuk menutup", 11f, palette.textSecondary)
            )
            lines.forEach { line ->
                line.gravity = Gravity.CENTER
                line.setPadding(0, dp(8), 0, 0)
                card.addView(line, LinearLayout.LayoutParams(-1, -2))
            }

            overlay.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
                setMargins(dp(32), dp(24), dp(32), dp(24))
            })
            root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            overlayRef = overlay
            overlay.animate().alpha(1f).setDuration(200L).start()

            val close = View.OnClickListener {
                clearBlurAndOverlaySafely()
                orbView?.let { orb ->
                    orb.visibility = View.VISIBLE
                    orb.animate().scaleX(1.15f).scaleY(1.15f).setDuration(130L).withEndAction {
                        orb.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
                    }.start()
                }
            }
            overlay.setOnClickListener(close)
            card.setOnClickListener(close)
            mascot.setOnClickListener(close)

            val task = Runnable { close.onClick(overlay) }
            dismissTask = task
            handler.postDelayed(task, 2600L)
        }
    }

    fun clearBlurAndOverlaySafely() {
        greetingGeneration++
        dismissTask?.let { handler.removeCallbacks(it) }
        dismissTask = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { shellRef?.setRenderEffect(null) }
        }
        overlayRef?.let { overlay ->
            overlay.animate().cancel()
            rootRef?.removeView(overlay)
        }
        overlayRef = null
        rootRef = null
        shellRef = null
    }

    private val faqs = listOf(
        Faq(
            "Multi-akun", "Bagaimana akun ChatGPT dipisahkan?",
            "Tiap akun menyimpan cookie dan localStorage sendiri di data privat aplikasi. Saat berpindah, sesi lama dibersihkan lalu sesi akun tujuan dipulihkan. Jika sesi kedaluwarsa, login ulang di chatgpt.com. Ketentuan dan batas pemakaian OpenAI tetap berlaku; berbagi akun atau menghindari batas bisa membuat akun ditangguhkan."
        ),
        Faq(
            "Backup", "Bagaimana Export dan Import JSON bekerja?",
            "Backup dibuat manual: Export semua akun atau satu akun. Saat Import, pilih Merge untuk menggabungkan atau Replace untuk mengganti data. API key tidak ikut secara default. File backup bisa memuat sesi login, jadi simpan seperti kata sandi dan jangan dibagikan."
        ),
        Faq(
            "Token Meter", "Apa beda o200k_base dan cl100k_base?",
            "Keduanya cara memecah teks menjadi token. o200k_base dipakai keluarga GPT-4o, sedangkan cl100k_base dipakai GPT-4 dan GPT-3.5 lama. Angka di aplikasi adalah estimasi berbobot menurut model dan tingkat penalaran, bukan hitungan resmi kuota dari OpenAI."
        ),
        Faq(
            "Orkestrator", "Apa itu Orkestrator Selektif dan Neural Topology?",
            "Orkestrator Selektif mengirim tugas ke akun yang kamu centang. Neural Topology menampilkan status tiap akun: siap, mengirim, menjawab, selesai, atau terkena batas. Ketuk simpul akun untuk melihat atau membuka chatnya."
        ),
        Faq(
            "Upload", "Bisa kirim banyak file, foto kamera, atau voice note?",
            "Pakai tombol lampiran untuk memilih beberapa file atau mengambil foto. Rekaman suara bisa dilampirkan sebagai file audio. Jenis dan ukuran file yang diterima tetap ditentukan oleh ChatGPT dan paket akunmu."
        ),
        Faq(
            "Download", "File unduhan tersimpan di mana?",
            "Langsung di /storage/emulated/0/Download/ tanpa subfolder. PDF, ZIP, DOCX, gambar, kode, dan backup JSON semuanya masuk ke sana."
        ),
        Faq(
            "Keamanan", "Bagaimana API key diperlakukan?",
            "API key hanya kamu isi sendiri di menu Atur dan tampil tersamar. Key dipakai untuk fitur AI tambahan dan tidak ikut backup secara default. Tanpa key, perpindahan akun dan FAQ ini tetap berfungsi."
        ),
        Faq(
            "Tampilan", "Bagaimana mengganti Dark atau Light Mode?",
            "Pakai tombol ganti tema. Pilihanmu disimpan dan dipakai lagi saat aplikasi dibuka."
        )
    )

    fun showFaqDialog() {
        val palette = ThemeManager.palette(activity, db)
        var dialog: AlertDialog? = null
        var askJob: Job? = null

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = ThemeManager.cardBg(palette.surface, palette.border, 22)
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerMascot = OctopusMascotOrbView(activity).apply { setPalette(palette) }
        header.addView(headerMascot, LinearLayout.LayoutParams(dp(44), dp(44)))
        val title = label("FAQ GPT Vault Hub", 17f, palette.textPrimary, true).apply {
            setPadding(dp(10), 0, dp(8), 0)
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val closeButton = Button(activity).apply {
            text = "Tutup"
            isAllCaps = false
            setOnClickListener { dialog?.dismiss() }
        }
        ThemeManager.stylePill(closeButton, palette.card, palette.textPrimary, palette.border)
        header.addView(closeButton, LinearLayout.LayoutParams(-2, dp(40)))
        card.addView(header)

        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        faqs.forEach { faq ->
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = ThemeManager.cardBg(palette.card, palette.border)
            }
            item.addView(label(faq.category, 11f, palette.accent, true))
            item.addView(label(faq.question, 13f, palette.textPrimary, true))
            val answer = label(faq.answer, 12.5f, palette.textSecondary).apply {
                setPadding(0, dp(8), 0, 0)
                visibility = View.GONE
            }
            item.addView(answer)
            item.setOnClickListener {
                answer.visibility = if (answer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            body.addView(item, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        val hasKey = db.setting("ai_api_key").isNotBlank()
        body.addView(label("Tanya FAQ dengan AI", 14f, palette.textPrimary, true).apply {
            setPadding(0, dp(16), 0, dp(4))
        })
        body.addView(
            label(
                if (hasKey) "Pertanyaanmu dikirim ke penyedia AI yang diatur di menu Atur."
                else "Isi API key di menu Atur untuk mengaktifkan fitur ini. FAQ di atas tetap bisa dibaca offline.",
                12f, palette.textSecondary
            )
        )

        val input = EditText(activity).apply {
            hint = "Tulis pertanyaan tentang aplikasi"
            textSize = 13f
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textSecondary)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 4
            isEnabled = hasKey
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = ThemeManager.cardBg(palette.card, palette.border, 12)
        }
        body.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val askButton = Button(activity).apply {
            text = "Tanya Gurita"
            isAllCaps = false
            isEnabled = hasKey
        }
        ThemeManager.stylePill(askButton, palette.accentSoft, palette.textPrimary, palette.accent)
        body.addView(askButton, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })

        val reply = label("", 12.5f, palette.textPrimary).apply {
            setTextIsSelectable(true)
            visibility = View.GONE
            setPadding(dp(4), dp(10), dp(4), dp(4))
        }
        body.addView(reply)

        askButton.setOnClickListener {
            val question = input.text.toString().trim()
            val apiKey = db.setting("ai_api_key").trim()
            reply.visibility = View.VISIBLE
            if (question.isEmpty()) {
                reply.text = "Tulis pertanyaanmu dulu."
            } else if (apiKey.isEmpty()) {
                reply.text = "API key belum diisi di menu Atur."
            } else {
                askButton.isEnabled = false
                reply.text = "Gurita sedang menyiapkan jawaban..."
                askJob = scope.launch {
                    try {
                        val result = aiClient.generateFast(
                            apiKey = apiKey,
                            preferredModel = db.setting("ai_model"),
                            systemInstruction = guardrail(),
                            userPrompt = question,
                            maxOutputTokens = 1000,
                            baseUrl = db.setting("ai_base_url"),
                            backupModel = db.setting("ai_backup_model")
                        )
                        reply.text = if (result.ok) result.text
                        else "Gagal mendapat jawaban. Cek internet dan API key di menu Atur."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reply.text = "Gagal mendapat jawaban. Cek internet dan API key di menu Atur."
                    } finally {
                        askButton.isEnabled = true
                    }
                }
            }
        }

        val scroll = ScrollView(activity).apply { addView(body) }
        val height = (activity.resources.displayMetrics.heightPixels * 0.64f).toInt()
        card.addView(scroll, LinearLayout.LayoutParams(-1, height))

        val built = AlertDialog.Builder(activity).setView(card).create()
        dialog = built
        built.setOnDismissListener { askJob?.cancel() }
        built.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        built.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        built.show()
    }

    private fun guardrail(): String = listOf(
        "Kamu asisten FAQ aplikasi Android GPT Vault Hub. Jawab dalam bahasa Indonesia, ringkas, maksimal 5 kalimat.",
        "Jawab hanya seputar aplikasi ini. Tolak dengan sopan pertanyaan di luar topik.",
        "Jangan membantu menghindari batas pemakaian, deteksi, atau ketentuan layanan OpenAI.",
        "Jika tidak tahu, katakan tidak tahu. Jangan mengarang fitur.",
        "Fakta aplikasi:",
        faqs.joinToString("\n") { "- ${it.question} ${it.answer}" }
    ).joinToString("\n")
}
