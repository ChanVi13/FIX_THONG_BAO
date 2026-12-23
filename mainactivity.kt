package com.example.notifixer

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.*
import kotlin.system.exitProcess

private const val REQ_SHIZUKU = 1001
private const val TEST_CHANNEL_ID = "notifixer_verify"
private const val TEST_NOTIFY_ID = 7701

data class MonitoredApp(val label: String, val pkg: String)

private val TARGET_APPS = listOf(
    MonitoredApp("Zalo", "com.zing.zalo"),
    MonitoredApp("Messenger", "com.facebook.orca"),
    MonitoredApp("Facebook", "com.facebook.katana"),
    MonitoredApp("Telegram", "org.telegram.messenger"),
    MonitoredApp("Viber", "com.viber.voip"),
    MonitoredApp("WhatsApp", "com.whatsapp")
)

private val WATCH_MAP = TARGET_APPS.associate { it.pkg to it.label }

/* =========================================================
 * 1. Shizuku UserService (chạy lệnh shell quyền ADB)
 * ========================================================= */
class NotiShellService : IShellService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String): String = runCatching {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        val out = BufferedReader(InputStreamReader(proc.inputStream)).readText().trim()
        val err = BufferedReader(InputStreamReader(proc.errorStream)).readText().trim()
        val code = proc.waitFor()
        when {
            out.isNotEmpty() && err.isNotEmpty() -> "$out\nERR: $err"
            out.isNotEmpty() -> out
            err.isNotEmpty() -> "ERR: $err"
            else -> "OK ($code)"
        }
    }.getOrElse { "Lỗi thực thi: ${it.message}" }
}

/* =========================================================
 * 2. Lưu nhật ký trạng thái xử lý thông báo (tối đa 100 dòng)
 * ========================================================= */
object NotiLogStore {
    private const val LOG_FILE = "noti_status_log.txt"
    private const val MAX_LINES = 100
    private val fmt = SimpleDateFormat("HH:mm:ss dd/MM", Locale.getDefault())

    @Synchronized
    fun append(context: Context, tag: String, detail: String) {
        val file = File(context.filesDir, LOG_FILE)
        val line = "[${fmt.format(Date())}] [$tag] $detail"
        val existing = if (file.exists()) file.readLines() else emptyList()
        val updated = (listOf(line) + existing).take(MAX_LINES)
        file.writeText(updated.joinToString("\n"))
    }

    fun readAll(context: Context): List<String> {
        val file = File(context.filesDir, LOG_FILE)
        return if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()
    }

    fun clear(context: Context) {
        File(context.filesDir, LOG_FILE).delete()
    }
}

/* =========================================================
 * 3. Lắng nghe thông báo thực tế để ghi nhật ký kiểm tra
 * (Cần khai báo <service android:name=".NotiMonitorService" .../> trong AndroidManifest.xml)
 * ========================================================= */
class NotiMonitorService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val label = WATCH_MAP[sbn.packageName]
            ?: if (sbn.packageName == packageName) "NotiFixer Test" else return

        val n = sbn.notification
        val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (isOngoing) return

        val hasBubble = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            n.bubbleMetadata != null
        } else false
        val bubbleTag = if (hasBubble) "Có bong bóng" else "Không bong bóng"
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.channelId else "legacy"
        NotiLogStore.append(this, "NHẬN", "$label • $bubbleTag • channel=$channelId")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        val label = WATCH_MAP[sbn.packageName] ?: return
        val reasonText = when (reason) {
            REASON_CANCEL -> "Người dùng xóa"
            REASON_APP_CANCEL -> "App tự thu hồi"
            REASON_LISTENER_CANCEL -> "Hệ thống/app khác hủy"
            else -> "reason=$reason"
        }
        NotiLogStore.append(this, "ĐÃ GỠ", "$label • $reasonText")
    }
}

/* =========================================================
 * 4. Kiểm tra quyền hệ thống & nhắc bật Tự khởi chạy
 * ========================================================= */
data class SystemHealthCheck(
    val batteryUnrestricted: Boolean,
    val listenerEnabled: Boolean,
    val autostartConfirmed: Boolean
)

object StartupCheckHelper {
    private const val PREF = "notifixer_prefs"
    private const val KEY_AUTOSTART_OK = "autostart_confirmed"

    fun inspect(context: Context): SystemHealthCheck {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(context.packageName)

        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        val listenerOk = enabledListeners.contains(context.packageName)

        val autostartOk = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTOSTART_OK, false)

        return SystemHealthCheck(
            batteryUnrestricted = batteryOk,
            listenerEnabled = listenerOk,
            autostartConfirmed = autostartOk
        )
    }

    fun setAutostartConfirmed(context: Context, confirmed: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTOSTART_OK, confirmed)
            .apply()
        NotiLogStore.append(
            context,
            "QUYỀN",
            if (confirmed) "Người dùng đã xác nhận bật Tự khởi chạy" else "Đặt lại nhắc Tự khởi chạy"
        )
    }

    fun openListenerSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}

/* =========================================================
 * 5. Giao diện chính (Futuristic Dark Theme + Jetpack Compose)
 * ========================================================= */
private val BgDark = Color(0xFF060B16)
private val CardDark = Color(0xFF0D1527)
private val CyanAccent = Color(0xFF22D3EE)
private val IndigoAccent = Color(0xFF6366F1)
private val EmeraldOk = Color(0xFF10B981)
private val RoseWarn = Color(0xFFF43F5E)
private val TextMuted = Color(0xFF94A3B8)

class MainActivity : ComponentActivity() {

    private var shell by mutableStateOf<IShellService?>(null)
    private var connected by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var stateMsg by mutableStateOf("Chưa kết nối Shizuku")
    private var logs by mutableStateOf("")
    private var fixedSet by mutableStateOf(setOf<String>())
    private var health by mutableStateOf(SystemHealthCheck(false, false, false))
    private var notiLogs by mutableStateOf<List<String>>(emptyList())

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, NotiShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("noti_shell")
            .debuggable(false)
            .version(1)
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            shell = IShellService.Stub.asInterface(binder)
            connected = true
            stateMsg = "Đã sẵn sàng fix qua Shizuku"
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shell = null
            connected = false
            stateMsg = "Mất kết nối Shizuku"
        }
    }

    private val permCallback = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQ_SHIZUKU && result == PackageManager.PERMISSION_GRANTED) {
            Shizuku.bindUserService(serviceArgs, conn)
        } else {
            stateMsg = "Bạn chưa cấp quyền Shizuku cho app"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(permCallback)
        refreshShizuku(askIfNeeded = false)

        setContent {
            val notifyPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) scheduleTestBanner()
                else stateMsg = "Cần cấp quyền thông báo để test"
            }

            MaterialTheme(colorScheme = darkColorScheme(background = BgDark, surface = CardDark, primary = CyanAccent)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF0A1224), BgDark, Color(0xFF040710))
                            )
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Header Card
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = CardDark),
                            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.25f))
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "NOTIFIXER OS • SYSTEM CORE",
                                    color = CyanAccent,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Fix Thông Báo & Bong Bóng",
                                    color = Color.White,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "${Build.MANUFACTURER.uppercase()} ${Build.MODEL} • Android ${Build.VERSION.RELEASE}",
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                HorizontalDivider(color = Color.White.copy(alpha = 0.08f), modifier = Modifier.padding(vertical = 6.dp))
                                Text(
                                    "Trạng thái: $stateMsg",
                                    color = if (connected) CyanAccent else Color(0xFFFBBF24),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        // Autostart & Notification Listener Reminder Card
                        if (!health.autostartConfirmed || !health.listenerEnabled) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1019)),
                                border = BorderStroke(1.dp, RoseWarn.copy(alpha = 0.45f))
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "Cần hoàn tất quyền hệ thống",
                                        color = Color(0xFFFECDD3),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    if (!health.autostartConfirmed) {
                                        Text(
                                            "• Chưa xác nhận bật Tự khởi chạy theo hãng (máy nội địa sẽ giết app nền nếu tắt).",
                                            color = Color(0xFFFFE4E6),
                                            fontSize = 12.sp
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = { openVendorAutostart() },
                                                colors = ButtonDefaults.buttonColors(containerColor = RoseWarn),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Mở ngay", color = Color.White, fontSize = 12.sp)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    StartupCheckHelper.setAutostartConfirmed(this@MainActivity, true)
                                                    health = StartupCheckHelper.inspect(this@MainActivity)
                                                    notiLogs = NotiLogStore.readAll(this@MainActivity)
                                                },
                                                border = BorderStroke(1.dp, RoseWarn.copy(alpha = 0.6f)),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Tôi đã bật", color = Color(0xFFFECDD3), fontSize = 12.sp)
                                            }
                                        }
                                    }
                                    if (!health.listenerEnabled) {
                                        Text(
                                            "• Chưa cấp quyền Truy cập thông báo để ghi nhật ký.",
                                            color = Color(0xFFFFE4E6),
                                            fontSize = 12.sp
                                        )
                                        OutlinedButton(
                                            onClick = { StartupCheckHelper.openListenerSettings(this@MainActivity) },
                                            border = BorderStroke(1.dp, RoseWarn.copy(alpha = 0.6f)),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text("Cấp quyền nghe thông báo", color = Color(0xFFFECDD3), fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }

                        // Primary Controls
                        if (!connected) {
                            Button(
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = IndigoAccent),
                                onClick = { refreshShizuku(askIfNeeded = true) }
                            ) {
                                Text("Kết nối Shizuku", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        Button(
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            enabled = connected && !busy,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = BgDark),
                            onClick = { runFixBatch(TARGET_APPS) }
                        ) {
                            Text("Fix tất cả 1 chạm (${TARGET_APPS.size} app)", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            enabled = connected && !busy,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.45f)),
                            onClick = { runBubbleFix() }
                        ) {
                            Text("Bật Notification Bubbles (Android 11+)", color = CyanAccent)
                        }

                        // Target Apps Section
                        Text(
                            "ỨNG DỤNG MỤC TIÊU (${TARGET_APPS.size})",
                            color = TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 4.dp)
                        )

                        TARGET_APPS.forEach { app ->
                            val isFixed = app.pkg in fixedSet
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isFixed) Color(0xFF0A2420) else CardDark
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (isFixed) EmeraldOk.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.1f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isFixed) "${app.label}  •  OK" else app.label,
                                            color = if (isFixed) EmeraldOk else Color.White,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            text = app.pkg,
                                            color = TextMuted,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    OutlinedButton(
                                        enabled = connected && !busy,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        onClick = { runFixBatch(listOf(app)) }
                                    ) {
                                        Text(if (isFixed) "Fix lại" else "Fix", color = CyanAccent, fontSize = 12.sp)
                                    }
                                    OutlinedButton(
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        onClick = { openAppNotifyPage(app.pkg) }
                                    ) {
                                        Text("Cài đặt", color = Color.White, fontSize = 12.sp)
                                    }
                                }
                            }
                        }

                        // Quick Utilities
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.35f)),
                                onClick = {
                                    if (!openVendorAutostart()) {
                                        stateMsg = "Không thấy menu Tự khởi chạy, đã chuyển sang cài đặt pin"
                                    }
                                }
                            ) {
                                Text("Tự khởi chạy OEM", color = Color.White, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, IndigoAccent.copy(alpha = 0.55f)),
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        scheduleTestBanner()
                                    }
                                }
                            ) {
                                Text("Test thông báo (5s)", color = CyanAccent, fontSize = 12.sp)
                            }
                        }

                        // Persistent Notification Log Card
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = CardDark),
                            border = BorderStroke(1.dp, IndigoAccent.copy(alpha = 0.35f))
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Nhật ký thông báo (${notiLogs.size})",
                                        color = Color(0xFFC7D2FE),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { notiLogs = NotiLogStore.readAll(this@MainActivity) }) {
                                            Text("Làm mới", color = CyanAccent, fontSize = 11.sp)
                                        }
                                        TextButton(onClick = {
                                            NotiLogStore.clear(this@MainActivity)
                                            notiLogs = emptyList()
                                        }) {
                                            Text("Xóa", color = TextMuted, fontSize = 11.sp)
                                        }
                                    }
                                }
                                if (notiLogs.isEmpty()) {
                                    Text(
                                        "Chưa có sự kiện nào. Thử gửi tin nhắn hoặc bấm Test thông báo.",
                                        color = TextMuted,
                                        fontSize = 11.sp
                                    )
                                } else {
                                    notiLogs.take(15).forEach { entry ->
                                        Text(
                                            text = entry,
                                            color = Color(0xFFE2E8F0),
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }

                        // Shell Output Card
                        if (logs.isNotEmpty()) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF04070F)),
                                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.2f))
                            ) {
                                Text(
                                    text = logs,
                                    modifier = Modifier.padding(12.dp),
                                    color = Color(0xFFCBD5E1),
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        health = StartupCheckHelper.inspect(this)
        notiLogs = NotiLogStore.readAll(this)
    }

    private fun refreshShizuku(askIfNeeded: Boolean) {
        if (!Shizuku.pingBinder()) {
            connected = false
            stateMsg = "Shizuku chưa chạy"
            return
        }
        when {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ->
                Shizuku.bindUserService(serviceArgs, conn)
            askIfNeeded ->
                Shizuku.requestPermission(REQ_SHIZUKU)
            else ->
                stateMsg = "Shizuku đang chạy, bấm Kết nối để cấp quyền"
        }
    }

    private fun runFixBatch(apps: List<MonitoredApp>) {
        val svc = shell ?: return
        busy = true
        stateMsg = "Đang chạy lệnh fix qua Shizuku..."
        Thread {
            val report = buildString {
                for (app in apps) {
                    appendLine("[${app.label}] (${app.pkg})")
                    val cmds = listOf(
                        "dumpsys deviceidle whitelist +${app.pkg}",
                        "cmd appops set ${app.pkg} RUN_IN_BACKGROUND allow",
                        "cmd appops set ${app.pkg} RUN_ANY_IN_BACKGROUND allow",
                        "am set-standby-bucket ${app.pkg} active",
                        "cmd appops set ${app.pkg} SYSTEM_ALERT_WINDOW allow",
                        "cmd appops set ${app.pkg} POST_NOTIFICATION allow"
                    )
                    for (cmd in cmds) {
                        appendLine("• $cmd -> ${svc.exec(cmd)}")
                    }
                    appendLine()
                }
            }
            NotiLogStore.append(
                this@MainActivity,
                "ĐÃ FIX",
                "Chạy xong lệnh fix cho ${apps.joinToString { it.label }}"
            )
            val updatedLogs = NotiLogStore.readAll(this@MainActivity)
            runOnUiThread {
                fixedSet = fixedSet + apps.map { it.pkg }
                logs = report
                notiLogs = updatedLogs
                busy = false
                stateMsg = "Đã chạy xong lệnh fix"
            }
        }.start()
    }

    private fun runBubbleFix() {
        val svc = shell ?: return
        busy = true
        Thread {
            val before = svc.exec("settings get secure notification_bubbles")
            val setRes = svc.exec("settings put secure notification_bubbles 1")
            val after = svc.exec("settings get secure notification_bubbles")
            NotiLogStore.append(this@MainActivity, "ĐÃ FIX", "Bật Notification Bubbles ($before -> $after)")
            val updatedLogs = NotiLogStore.readAll(this@MainActivity)
            runOnUiThread {
                logs = "Bong bóng hệ thống: $before -> $after ($setRes)"
                notiLogs = updatedLogs
                busy = false
                stateMsg = "Đã bật Notification Bubbles"
            }
        }.start()
    }

    private fun openVendorAutostart(): Boolean {
        val mfr = Build.MANUFACTURER.lowercase()
        val routes = buildList {
            if ("xiaomi" in mfr || "redmi" in mfr || "poco" in mfr) {
                add("com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity")
            }
            if ("oppo" in mfr || "realme" in mfr || "oneplus" in mfr) {
                add("com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity")
                add("com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                add("com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity")
                add("com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity")
            }
            if ("vivo" in mfr || "iqoo" in mfr) {
                add("com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                add("com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
            }
            if ("huawei" in mfr || "honor" in mfr) {
                add("com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
            }
        }

        for ((pkg, cls) in routes) {
            val intent = Intent().apply {
                component = ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchSafely(intent)) return true
        }
        launchSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        return false
    }

    private fun openAppNotifyPage(pkg: String) {
        val notifyIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!launchSafely(notifyIntent)) {
            launchSafely(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", pkg, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    private fun scheduleTestBanner() {
        stateMsg = "Sẽ gửi thông báo test sau 5 giây..."
        window.decorView.postDelayed({ showTestBanner() }, 5000L)
    }

    private fun showTestBanner() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                TEST_CHANNEL_ID,
                "Kiểm tra thông báo",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowBubbles(true)
            }
            mgr.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(this, TEST_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Kiểm tra thông báo")
            .setContentText("Nếu banner này nổi lên khi đang thoát app hoặc chơi game thì đã ổn.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .build()
        mgr.notify(TEST_NOTIFY_ID, notif)
    }

    private fun launchSafely(intent: Intent): Boolean = runCatching {
        startActivity(intent)
        true
    }.getOrDefault(false)

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permCallback)
        runCatching { Shizuku.unbindUserService(serviceArgs, conn, true) }
    }
}