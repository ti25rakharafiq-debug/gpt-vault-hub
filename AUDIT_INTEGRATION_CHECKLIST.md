# Audit & Integration Checklist

## Modul per Akun
- [ ] 01: build system, manifest, resource, workflow
- [ ] 02: AppModels, ThemeManager, AccountDbHelper, PrivateSessionVault
- [ ] 03: SessionManager, QuotaResetReceiver, VaultHumanGuard
- [ ] 04: GptTokenMeter, WebViewTelemetrySyncEngine
- [ ] 05: OctopusMascotOrbView, OctopusMascotAndFaqManager
- [ ] 06: AiOrchestratorClient, SmartRouterIntelligenceManager
- [ ] 07: NeuralTopologyCanvasView
- [ ] 08: ChatGptDomScripts, RouterParallelAndScrollFixManager
- [ ] 09: PublicDownloadManager, BackupJsonManager
- [ ] 10: WebViewVaultController, DownloadAndSearchDialogs
- [ ] 11: SettingsAndAccountDialogs, QuickSwitcherAndGuideDialogs
- [ ] 12: RouterWorkspaceController, MainActivity, README, checklist ini

## Asumsi Akun 12 (kontrak tidak menyebutkan, cek jika kompilasi gagal)
- `HostBridge` dan `Callbacks` adalah interface nested di kelasnya.
- `planSwarmTasks` memakai parameter bernama: apiKey, preferredModel, rawPrompt, accountCount, baseUrl, backupModel, attachmentContext.
- `resolveTabColors` mengembalikan urutan (fill, teks, stroke).
- `updateTelemetryHud` menerima (Int, Long, Long); `onDispatchStarted` menerima List<Long>.
- `showQuickSwitcherGlassSheet` menerima activeAccountId bertipe Long?.
- `app_pin` disimpan sebagai teks biasa (bila di-hash oleh modul 11, samakan pembandingnya).

## Ketergantungan pada Manifest / Gradle (Akun 01)
- [ ] MainActivity: `screenOrientation="portrait"`, `launchMode="singleTask"`
- [ ] MainActivity: `configChanges="uiMode|orientation|screenSize|keyboardHidden"` agar ganti tema tidak menutup WebView
- [ ] Intent filter `SEND` dan `SEND_MULTIPLE`
- [ ] Izin INTERNET, POST_NOTIFICATIONS, CAMERA, RECORD_AUDIO, WRITE_EXTERNAL_STORAGE (maxSdkVersion 28)
- [ ] Dependensi: appcompat, activity-ktx, core-ktx, biometric, kotlinx-coroutines-android

## Uji Manual
- [ ] Tambah 2 akun, login, pindah tab, sesi tidak tertukar
- [ ] Ganti tema saat chat terbuka, halaman tidak termuat ulang
- [ ] Router Cabang A dan B, Stop, Buka Chat, Synthesis
- [ ] Share-In teks dan file, unduh file, backup lalu restore
- [ ] App Lock PIN dan biometrik

## Perintah Cek
```bash
grep -rnE "LocalGatewayServer|ClaudeTokenMeter|SharkMascotAndFaqManager|AutoBackupStorage|gemini_api_key|com\.claudevaulthub|claude\.ai|127\.0\.0\.1:9090" app/src
./gradlew :app:compileDebugKotlin --stacktrace
```
Perintah grep harus tidak menghasilkan baris apa pun.
