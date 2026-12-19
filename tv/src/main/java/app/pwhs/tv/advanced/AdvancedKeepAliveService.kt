package app.pwhs.tv.advanced

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import app.pwhs.tv.MainActivity
import app.pwhs.tv.R

/**
 * 第 2 层：前台服务常驻（高级页“后台保活”的载体）。
 * 读取 SharedPreferences 中的 API 地址/登录态，周期性验证会话与设备连接状态，
 * 并注册第 3 层看门狗；进程被杀后 START_STICKY 重建。
 */
class AdvancedKeepAliveService : Service() {

    private lateinit var workerThread: HandlerThread
    private lateinit var handler: Handler
    private var lastNotificationText = ""
    private var wheelReceiver: BroadcastReceiver? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!AdvancedPrefs.keepAliveNeeded(this@AdvancedKeepAliveService)) {
                stopSelf()
                return
            }
            if (AdvancedPrefs.backgroundEnabled(this@AdvancedKeepAliveService)) syncOnce()
            if (::handler.isInitialized) {
                handler.postDelayed(this, SYNC_INTERVAL_MS)
            }
        }
    }

    /** 发动机转速轮询（1s）：rpm ≥ 400 保持 5s → 按「变量等式」开启主驾座椅加热（EngineHeat.pollOnce）。 */
    private val engineTick = object : Runnable {
        override fun run() {
            runCatching { EngineHeat.pollOnce(this@AdvancedKeepAliveService) }
                .onFailure { android.util.Log.w("CarTools", "转速轮询异常：${it.javaClass.simpleName}: ${it.message}") }
            if (::handler.isInitialized) handler.postDelayed(this, ENGINE_HEAT_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildNotification("后台保活运行中"))
        ensureWheelMediaKeys()
        workerThread = HandlerThread("advanced-keepalive").apply { start() }
        handler = Handler(workerThread.looper)
        scheduleWatchdog()
        handler.post(tick)
        handler.post(engineTick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AdvancedPrefs.keepAliveNeeded(this)) {
            ensureWheelMediaKeys() // 走"接管已关闭"分支：注销按键接收器
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(buildNotification(lastNotificationText.ifBlank { "后台保活运行中" }))
        ensureWheelMediaKeys()
        scheduleWatchdog()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterWheelReceiver()
        if (::handler.isInitialized) handler.removeCallbacksAndMessages(null)
        if (::workerThread.isInitialized) workerThread.quitSafely()
        super.onDestroy()
    }

    private fun unregisterWheelReceiver() {
        wheelReceiver?.let { r ->
            runCatching { unregisterReceiver(r) }
            android.util.Log.i("CarTools", "方向盘媒体键接收器已注销")
        }
        wheelReceiver = null
    }

    /**
     * 1:1 照 base.apk CarToolsService.ensureWheelMediaKeys：
     *   开关关掉 → 不注册（并注销已注册的接收器）；
     *   否则 MediaKeySetup.ensure → NeteasePlayback.ensure → AuxioPlayback.ensure → 动态注册车机媒体键广播接收器。
     *
     * 现场修正（"接管开关 关闭后再打开 无效"）：
     *   - 关闭时真正注销接收器、断开播放器会话探针；
     *   - 每次开启都先注销再重新注册一份新的接收器，并重置去抖、刷新一次可见窗口，
     *     保证关→开之后通道是全新的（不依赖旧注册是否还活着）。
     */
    private fun ensureWheelMediaKeys() {
        if (!AdvancedPrefs.mediaTakeover(this)) {
            unregisterWheelReceiver()
            runCatching { NeteasePlayback.stop() }
            runCatching { AuxioPlayback.stop() }
            android.util.Log.i("CarTools", "媒体键接管已关闭：已注销按键接收器")
            return
        }
        MediaKeySetup.ensure(this)
        NeteasePlayback.ensure(this)
        AuxioPlayback.ensure(this)
        unregisterWheelReceiver()
        registerWheelReceiver()
        MediaKeyDispatcher.resetDebounce()
        val resynced = WheelKeyAccessibilityService.requestResync()
        android.util.Log.i(
            "CarTools",
            "媒体键接管已开启：按键接收器已注册（无障碍=${WheelKeyAccessibilityService.isEnabled(this)} resync=$resynced）",
        )
    }

    /**
     * 把方向盘媒体键接收器挂到本服务进程上（照 base 用 ContextCompat.registerReceiver + RECEIVER_EXPORTED）。
     *
     * 车机按键发的是隐式广播，清单(manifest)注册的接收器在后台态会被判 Skipped，
     * 只有运行时注册才稳定收到；以前只有 Application.onCreate 里注册，
     * 也就是「用户必须手动打开一次 APP」才生效，车机重启后按键就没反应。
     */
    private fun registerWheelReceiver() {
        val receiver = WheelMediaReceiver()
        val filter = IntentFilter().apply {
            addAction(MediaKeyDispatcher.ACTION_CARPLAY_MEDIA)
            addAction(MediaKeyDispatcher.ACTION_CARPLAY_MEDIA_FAST)
            addAction(MediaKeyDispatcher.ACTION_CARPLAY_SIRIKEY)
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            wheelReceiver = receiver
            android.util.Log.i("CarTools", "方向盘媒体键接收器已在保活服务中注册")
        }.onFailure {
            android.util.Log.w("CarTools", "服务内注册媒体键接收器失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun syncOnce() {
        // 先直读车况并落本地：即使云端连不上，高级页也能显示车机真实温度/转速
        runCatching {
            val temp = CarSignals.readOutsideTemperatureSignal(this)
            temp.value?.let { AdvancedPrefs.saveOutsideTemp(this, it) }
            CarSignals.readEngineRpmSignal(this)
        }.onFailure { android.util.Log.w("CarTools", "车况直读失败：${it.message}") }

        val base = AdvancedPrefs.baseUrl(this)
        val token = AdvancedPrefs.token(this)
        try {
            // 先查询云端登录开关：关闭时免登录，直接用空 token 拉取状态
            val policy = AdvancedApi(base, null).authPolicy()
            val loginRequired = policy.optBoolean("login_required", true)
            if (loginRequired && token.isBlank()) {
                updateStatus("未登录，等待高级页配置")
                return
            }
            val api = AdvancedApi(base, if (loginRequired) token else "")
            val me = api.me()
            val device = api.deviceStatus().optJSONObject("device")
            val model = device?.optString("model").orEmpty()
            val state = device?.optString("state").orEmpty().ifBlank { "unknown" }
            val status = "已连接 · ${model.ifBlank { state }}"
            AdvancedPrefs.saveSyncStatus(this, status)
            updateStatus("后台保活 · ${me.optString("username", "")} · $status")
        } catch (e: Exception) {
            val msg = e.message ?: "连接失败"
            AdvancedPrefs.saveSyncStatus(this, "连接失败：$msg")
            updateStatus("后台保活 · 连接失败：$msg")
        }
    }

    private fun updateStatus(text: String) {
        if (text == lastNotificationText) return
        lastNotificationText = text
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun scheduleWatchdog() {
        val am = getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(this, AdvancedWatchdogReceiver::class.java).setAction(ACTION_WATCHDOG)
        val pi = PendingIntent.getBroadcast(
            this,
            WATCHDOG_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val triggerAt = SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "高级后台保活",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "保持与本地功能 API 的连接与配置同步"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_advanced)
            .setContentTitle("通用安装 · 后台保活")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "advanced_keepalive"
        const val NOTIFICATION_ID = 2401
        const val ACTION_WATCHDOG = "app.pwhs.tv.advanced.WATCHDOG"
        const val WATCHDOG_REQUEST_CODE = 2402
        const val SYNC_INTERVAL_MS = 60_000L
        const val WATCHDOG_INTERVAL_MS = 10 * 60_000L
        const val ENGINE_HEAT_INTERVAL_MS = 1_000L

        fun start(ctx: Context) {
            val intent = Intent(ctx, AdvancedKeepAliveService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, AdvancedKeepAliveService::class.java)) }
        }
    }
}