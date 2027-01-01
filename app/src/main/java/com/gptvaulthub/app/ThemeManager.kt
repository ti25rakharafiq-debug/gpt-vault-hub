package com.gptvaulthub.app

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.webkit.WebView
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import kotlin.math.roundToInt

object ThemeManager {

    const val MODE_SYSTEM = "system"
    const val MODE_LIGHT = "light"
    const val MODE_DARK = "dark"

    data class Palette(
        val isDark: Boolean,
        val background: Int,
        val surface: Int,
        val card: Int,
        val cardElevated: Int,
        val border: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val accent: Int,
        val accentSoft: Int,
        val success: Int,
        val successBg: Int,
        val warning: Int,
        val warningBg: Int,
        val danger: Int,
        val dangerBg: Int,
        val info: Int,
        val infoBg: Int,
        val statusBar: Int,
        val navBar: Int,
        val glassStart: Int,
        val glassEnd: Int,
        val glassStroke: Int
    )

    val PASTEL_LIGHT_HEX: List<String> = listOf(
        "#A5B4FC", // Indigo
        "#86EFAC", // Mint
        "#FDE68A", // Amber
        "#7DD3FC", // Sky
        "#D8B4FE", // Lavender
        "#FDA4AF", // Rose
        "#5EEAD4", // Teal
        "#FDBA74", // Peach
        "#BEF264", // Lime
        "#CBD5E1"  // Slate
    )

    private val LIGHT_PALETTE = Palette(
        isDark = false,
        background = Color.parseColor("#F6F7FB"),
        surface = Color.parseColor("#FFFFFF"),
        card = Color.parseColor("#EEF1F7"),
        cardElevated = Color.parseColor("#FFFFFF"),
        border = Color.parseColor("#D7DFEB"),
        textPrimary = Color.parseColor("#181F2E"),
        textSecondary = Color.parseColor("#5B667A"),
        accent = Color.parseColor("#5B5CE6"),
        accentSoft = Color.parseColor("#E9EBFE"),
        success = Color.parseColor("#15803D"),
        successBg = Color.parseColor("#DCFCE7"),
        warning = Color.parseColor("#B45309"),
        warningBg = Color.parseColor("#FEF3C7"),
        danger = Color.parseColor("#DC2626"),
        dangerBg = Color.parseColor("#FEE2E2"),
        info = Color.parseColor("#0369A1"),
        infoBg = Color.parseColor("#E0F2FE"),
        statusBar = Color.parseColor("#F6F7FB"),
        navBar = Color.parseColor("#FFFFFF"),
        glassStart = Color.parseColor("#E8FFFFFF"),
        glassEnd = Color.parseColor("#D4EEF1F7"),
        glassStroke = Color.parseColor("#99CBD5E1")
    )

    private val DARK_PALETTE = Palette(
        isDark = true,
        background = Color.parseColor("#0B1020"),
        surface = Color.parseColor("#12182B"),
        card = Color.parseColor("#18213A"),
        cardElevated = Color.parseColor("#1F2A48"),
        border = Color.parseColor("#2B385B"),
        textPrimary = Color.parseColor("#F1F5F9"),
        textSecondary = Color.parseColor("#9AA8C3"),
        accent = Color.parseColor("#818CF8"),
        accentSoft = Color.parseColor("#242C52"),
        success = Color.parseColor("#4ADE80"),
        successBg = Color.parseColor("#122E24"),
        warning = Color.parseColor("#FBBF24"),
        warningBg = Color.parseColor("#33250E"),
        danger = Color.parseColor("#F87171"),
        dangerBg = Color.parseColor("#3A1620"),
        info = Color.parseColor("#38BDF8"),
        infoBg = Color.parseColor("#102A43"),
        statusBar = Color.parseColor("#0B1020"),
        navBar = Color.parseColor("#12182B"),
        glassStart = Color.parseColor("#E018213A"),
        glassEnd = Color.parseColor("#D012182B"),
        glassStroke = Color.parseColor("#804B5E8B")
    )

    private fun normalizeMode(mode: String): String = when (mode.trim().lowercase()) {
        MODE_LIGHT -> MODE_LIGHT
        MODE_DARK -> MODE_DARK
        else -> MODE_SYSTEM
    }

    fun isDarkActive(context: Context, db: AccountDbHelper): Boolean {
        return when (normalizeMode(db.setting("theme_mode"))) {
            MODE_DARK -> true
            MODE_LIGHT -> false
            else -> {
                val nightMask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightMask == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    fun palette(context: Context, db: AccountDbHelper): Palette {
        return if (isDarkActive(context, db)) DARK_PALETTE else LIGHT_PALETTE
    }

    fun cycleMode(db: AccountDbHelper): String {
        val next = when (normalizeMode(db.setting("theme_mode"))) {
            MODE_SYSTEM -> MODE_LIGHT
            MODE_LIGHT -> MODE_DARK
            else -> MODE_SYSTEM
        }
        db.saveSetting("theme_mode", next)
        return next
    }

    fun applyMode(activity: AppCompatActivity, mode: String) {
        val targetNightMode = when (normalizeMode(mode)) {
            MODE_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            MODE_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != targetNightMode) {
            AppCompatDelegate.setDefaultNightMode(targetNightMode)
        }
        runCatching { activity.delegate.applyDayNight() }
    }

    fun applyWindowBars(activity: AppCompatActivity, palette: Palette) {
        val window = activity.window ?: return
        runCatching {
            window.statusBarColor = palette.statusBar
            window.navigationBarColor = palette.navBar
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !palette.isDark
            controller.isAppearanceLightNavigationBars = !palette.isDark
        }
    }

    @Suppress("DEPRECATION")
    fun applyWebViewDarkMode(webView: WebView, isDark: Boolean) {
        runCatching {
            val settings = webView.settings
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
            ) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, isDark)
                return@runCatching
            }

            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                val mode = if (isDark) {
                    WebSettingsCompat.FORCE_DARK_ON
                } else {
                    WebSettingsCompat.FORCE_DARK_OFF
                }
                WebSettingsCompat.setForceDark(settings, mode)

                if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                    WebSettingsCompat.setForceDarkStrategy(
                        settings,
                        WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                    )
                }
            }
        }
    }

    fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    fun stylePill(
        button: Button,
        fill: Int,
        textColor: Int,
        stroke: Int,
        radiusDp: Int = 18,
        strokeDp: Int = 1
    ) {
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = dp(button.context, radiusDp).toFloat()
            if (strokeDp > 0) {
                setStroke(dp(button.context, strokeDp), stroke)
            }
        }
        button.backgroundTintList = null
        button.background = drawable
        button.setTextColor(textColor)
        button.isAllCaps = false
    }

    fun cardBg(
        fill: Int,
        stroke: Int,
        radiusDp: Int = 14,
        strokeDp: Int = 1
    ): GradientDrawable {
        val density = Resources.getSystem().displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = density * radiusDp
            if (strokeDp > 0) {
                setStroke((density * strokeDp).roundToInt().coerceAtLeast(1), stroke)
            }
        }
    }

    fun resolveTabColors(hexColor: String, isDark: Boolean): Triple<Int, Int, Int> {
        val fallback = Color.parseColor(PASTEL_LIGHT_HEX.first())
        val base = runCatching { Color.parseColor(hexColor.trim()) }.getOrElse { fallback }
        val opaqueBase = ColorUtils.setAlphaComponent(base, 0xFF)

        if (isDark) {
            val darkSurface = DARK_PALETTE.card
            val fill = ColorUtils.blendARGB(darkSurface, opaqueBase, 0.34f)
            var text = ColorUtils.blendARGB(opaqueBase, Color.WHITE, 0.62f)
            if (ColorUtils.calculateContrast(text, fill) < 4.8) {
                text = DARK_PALETTE.textPrimary
            }
            val stroke = ColorUtils.blendARGB(opaqueBase, darkSurface, 0.20f)
            return Triple(fill, text, stroke)
        } else {
            var fill = ColorUtils.blendARGB(opaqueBase, Color.WHITE, 0.22f)
            val darkText = LIGHT_PALETTE.textPrimary
            if (ColorUtils.calculateContrast(darkText, fill) < 4.8) {
                fill = ColorUtils.blendARGB(opaqueBase, Color.WHITE, 0.55f)
            }
            val stroke = ColorUtils.blendARGB(opaqueBase, Color.parseColor("#334155"), 0.28f)
            return Triple(fill, darkText, stroke)
        }
    }

    fun modeIcon(mode: String, isDark: Boolean): String = when (normalizeMode(mode)) {
        MODE_LIGHT -> "☀️"
        MODE_DARK -> "🌙"
        else -> if (isDark) "🌓" else "🌗"
    }
}
