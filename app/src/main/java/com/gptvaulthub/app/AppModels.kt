package com.gptvaulthub.app

import android.net.Uri

data class Account(
    val id: Long,
    val label: String,
    val cookiesJson: String,
    val localStorageJson: String,
    val promptCount: Int,
    val maxMessages: Int,
    val resetTs: Long,
    val isLimited: Boolean,
    val detectedEmail: String = "",
    val tabColor: String = "#A5B4FC",
    val sortOrder: Int = 0,
    val fingerprintProfile: Int = 0,
    val healthScore: Int = 100,
    val totalSuccess: Int = 0,
    val totalErrors: Int = 0,
    val lastLatencyMs: Long = 0L,
    val cooldownUntil: Long = 0L,
    val tokensUsed: Int = 0,
    val tokensBudget: Int = 60_000,
    val windowHours: Int = 3,
    val detectedModel: String = "GPT-4o",
    val detectedEffort: String = "Sedang",
    val threadContextTokens: Int = 0
)

data class UnifiedMessage(
    val id: Long,
    val role: String,
    val content: String,
    val routedAccount: String,
    val createdAt: Long
)

data class VaultDownload(
    val id: Long,
    val fileName: String,
    val filePath: String,
    val mimeType: String,
    val sourceAccount: String,
    val fileSize: Long,
    val createdAt: Long,
    val contentUri: String = ""
)

data class AccountConversation(
    val id: Long,
    val accountId: Long,
    val accountLabel: String,
    val title: String,
    val snippet: String,
    val url: String = "",
    val updatedAt: Long
)

data class ResolvedFileMeta(
    val fileName: String,
    val mimeType: String,
    val extension: String
)

data class UnifiedMessagePart(
    val role: String,
    val text: String
)

data class FingerprintProfile(
    val displayName: String,
    val model: String,
    val androidVersion: String,
    val platformVersion: String,
    val chromeMajor: String,
    val chromeFullVersion: String,
    val userAgent: String,
    val cores: Int,
    val memory: Int,
    val platform: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val devicePixelRatio: Double,
    val webglVendor: String,
    val webglRenderer: String
)

object DeviceProfiles {
    val ALL: List<FingerprintProfile> = listOf(
        FingerprintProfile(
            displayName = "Samsung Galaxy S24 Ultra (Android 14 • Chrome Mobile)",
            model = "SM-S928B",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.5,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "Samsung Galaxy A55 5G (Android 14 • Chrome Mobile)",
            model = "SM-A556E",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; SM-A556E) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Samsung",
            webglRenderer = "Samsung Xclipse 530"
        ),
        FingerprintProfile(
            displayName = "ASUS ROG Phone 8 Pro (Android 14 • Chrome Mobile)",
            model = "ASUS_AI2401_A",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; ASUS_AI2401_A) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "ASUS Zenfone 11 Ultra (Android 14 • Chrome Mobile)",
            model = "ASUS_AI2401_H",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; ASUS_AI2401_H) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "Google Pixel 9 Pro (Android 15 • Chrome Mobile)",
            model = "Pixel 9 Pro",
            androidVersion = "15",
            platformVersion = "15.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.0,
            webglVendor = "ARM",
            webglRenderer = "Mali-G715"
        ),
        FingerprintProfile(
            displayName = "Google Pixel 8a (Android 14 • Chrome Mobile)",
            model = "Pixel 8a",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8a) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "ARM",
            webglRenderer = "Mali-G715"
        ),
        FingerprintProfile(
            displayName = "Xiaomi 14 Ultra (Android 14 • Chrome Mobile)",
            model = "24030PN60G",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; 24030PN60G) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.5,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "OnePlus 12 (Android 14 • Chrome Mobile)",
            model = "CPH2581",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; CPH2581) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.5,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "Nothing Phone (2) (Android 14 • Chrome Mobile)",
            model = "A065",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; A065) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 730"
        ),
        FingerprintProfile(
            displayName = "Vivo X100 Pro (Android 14 • Chrome Mobile)",
            model = "V2324A",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; V2324A) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.0,
            webglVendor = "ARM",
            webglRenderer = "Immortalis-G720"
        ),
        FingerprintProfile(
            displayName = "Vivo V30 Pro 5G (Android 14 • Chrome Mobile)",
            model = "V2319",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; V2319) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.75,
            webglVendor = "ARM",
            webglRenderer = "Mali-G610"
        ),
        FingerprintProfile(
            displayName = "Vivo iQOO 12 5G (Android 14 • Chrome Mobile)",
            model = "I2220",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; I2220) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.0,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "OPPO Find X7 Ultra (Android 14 • Chrome Mobile)",
            model = "PHY110",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; PHY110) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.5,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "OPPO Reno11 Pro 5G (Android 14 • Chrome Mobile)",
            model = "CPH2607",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; CPH2607) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "ARM",
            webglRenderer = "Mali-G610"
        ),
        FingerprintProfile(
            displayName = "Redmi Note 13 Pro+ 5G (Android 14 • Chrome Mobile)",
            model = "23090RA98G",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; 23090RA98G) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.75,
            webglVendor = "ARM",
            webglRenderer = "Mali-G610"
        ),
        FingerprintProfile(
            displayName = "POCO F6 Pro (Android 14 • Chrome Mobile)",
            model = "23113RKC6G",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; 23113RKC6G) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 3.5,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 740"
        ),
        FingerprintProfile(
            displayName = "Xiaomi 13T Pro (Android 14 • Chrome Mobile)",
            model = "23078PND5G",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; 23078PND5G) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.75,
            webglVendor = "ARM",
            webglRenderer = "Immortalis-G715"
        ),
        FingerprintProfile(
            displayName = "Samsung Galaxy S23 FE (Android 14 • Chrome Mobile)",
            model = "SM-S711B",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; SM-S711B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Samsung",
            webglRenderer = "Samsung Xclipse 920"
        ),
        FingerprintProfile(
            displayName = "Samsung Galaxy Z Flip6 (Android 14 • Chrome Mobile)",
            model = "SM-F741B",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; SM-F741B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        ),
        FingerprintProfile(
            displayName = "Realme GT 6 (Android 14 • Chrome Mobile)",
            model = "RMX3851",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; RMX3851) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.75,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 735"
        ),
        FingerprintProfile(
            displayName = "Realme 12 Pro+ 5G (Android 14 • Chrome Mobile)",
            model = "RMX3840",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; RMX3840) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 710"
        ),
        FingerprintProfile(
            displayName = "Nothing Phone (2a) (Android 14 • Chrome Mobile)",
            model = "A142",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; A142) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "ARM",
            webglRenderer = "Mali-G610"
        ),
        FingerprintProfile(
            displayName = "Motorola Edge 50 Pro (Android 14 • Chrome Mobile)",
            model = "XT2403-2",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "130",
            chromeFullVersion = "130.0.6723.107",
            userAgent = "Mozilla/5.0 (Linux; Android 14; XT2403-2) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux armv8l",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.75,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 720"
        ),
        FingerprintProfile(
            displayName = "Sony Xperia 1 VI (Android 14 • Chrome Mobile)",
            model = "XQ-EC72",
            androidVersion = "14",
            platformVersion = "14.0.0",
            chromeMajor = "131",
            chromeFullVersion = "131.0.6778.135",
            userAgent = "Mozilla/5.0 (Linux; Android 14; XQ-EC72) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            cores = 8,
            memory = 8,
            platform = "Linux aarch64",
            screenWidth = 412,
            screenHeight = 915,
            devicePixelRatio = 2.625,
            webglVendor = "Qualcomm",
            webglRenderer = "Adreno (TM) 750"
        )
    )

    fun resolve(account: Account): FingerprintProfile {
        val rawIndex = if (account.fingerprintProfile >= 0) {
            account.fingerprintProfile
        } else {
            (account.id % ALL.size.toLong()).toInt()
        }
        val safeIndex = ((rawIndex % ALL.size) + ALL.size) % ALL.size
        return ALL[safeIndex]
    }
}

enum class AccountLiveState {
    READY,
    PROCESSING,
    DONE,
    LIMITED
}

enum class OrchestratorItemStatus {
    WAITING,
    PROCESSING,
    DONE,
    ERROR
}

data class OrchestratorTaskItem(
    val accountId: Long,
    val accountLabel: String,
    val taskTitle: String,
    val promptText: String,
    val attachedUris: List<Uri>,
    var status: OrchestratorItemStatus = OrchestratorItemStatus.WAITING,
    var latencyMs: Long = 0L,
    var errorNote: String = ""
)

object RouterStrategies {
    const val SELECTIVE = "selective_orchestrator"
    const val SMART_AUTO = "smart_auto"
    const val AUTO_SWARM = "auto_swarm"
    const val ROUND_ROBIN = "round_robin"
    const val LEAST_USED = "least_used"
    const val ARENA = "arena"
}
