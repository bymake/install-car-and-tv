package app.pwhs.tv

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.pwhs.tv.advanced.MediaKeyDispatcher
import app.pwhs.tv.advanced.VisteonProbe
import app.pwhs.tv.advanced.VisteonTempHunt
import app.pwhs.tv.advanced.WheelMediaReceiver

/**
 * 进程级入口：在进程存活期间“动态注册”方向盘媒体键接收器。
 *
 * 为什么必须动态注册：车机按方向盘上/下一曲时发的是隐式广播
 *   act=com.ts.cockpit.carplay.action.media  extra carplay_media_type=3/4
 * 而系统的广播调度会把“后台缓存态 App 的清单(manifest)接收器”直接判为 Skipped
 * （现场 `dumpsys activity broadcasts` 实证：Deliver 只给了 com.ts.cockpit.carplay，
 *  我们自己那条 manifest receiver 显示 Skipped）。运行时注册的接收器不受此限制，
 * 所以这里在 Application 里常驻注册一份，清单里那份保留作兜底。
 */
class CarToolsApp : Application() {

    private var wheelReceiver: BroadcastReceiver? = null
    private var probeReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        registerWheelMediaReceiver()
        registerProbeReceiver()
        // 进程一旦起来就把保活服务顶上：这样车机重启后只要有任何一次进程唤醒，
        // 方向盘媒体键接收器就能重新注册上（不再依赖用户手动打开 APP）。
        runCatching {
            if (app.pwhs.tv.advanced.AdvancedPrefs.keepAliveNeeded(this)) {
                app.pwhs.tv.advanced.AdvancedKeepAliveService.start(this)
            }
        }
        // 进程起来 12s 后自动跑一次 Visteon 只读探针（每个进程一次，只落日志）
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { VisteonProbe.probe(this) }
                .onFailure { Log.w(TAG, "Visteon 探针启动失败：${it.javaClass.simpleName}: ${it.message}") }
        }, 12_000)
    }

    /**
     * 现场触发入口（只读探针）：
     *   adb shell am broadcast -a app.pwhs.cartools.PROBE
     * 日志：adb logcat -s CarTools
     */
    private fun registerProbeReceiver() {
        if (probeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                Log.i(TAG, "收到探针触发广播：${intent?.action}")
                if (intent?.action == TEMPHUNT_ACTION) {
                    VisteonTempHunt.start(this@CarToolsApp)
                } else {
                    VisteonProbe.probe(this@CarToolsApp)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(PROBE_ACTION)
            addAction(TEMPHUNT_ACTION)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            probeReceiver = receiver
            Log.i(TAG, "Visteon 只读探针已注册，触发：$PROBE_ACTION")
        }.onFailure {
            Log.w(TAG, "注册探针广播失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun registerWheelMediaReceiver() {
        if (wheelReceiver != null) return
        val receiver = WheelMediaReceiver()
        val filter = IntentFilter().apply {
            addAction(MediaKeyDispatcher.ACTION_CARPLAY_MEDIA)
            addAction(MediaKeyDispatcher.ACTION_CARPLAY_MEDIA_FAST)
            addAction(MediaKeyDispatcher.ACTION_CARPLAY_SIRIKEY)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            wheelReceiver = receiver
            Log.i(TAG, "方向盘媒体键接收器已进程级动态注册：${MediaKeyDispatcher.ACTION_CARPLAY_MEDIA}")
        }.onFailure {
            Log.w(TAG, "动态注册媒体键接收器失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private companion object {
        const val TAG = "CarTools"
        const val PROBE_ACTION = "app.pwhs.cartools.PROBE"
        const val TEMPHUNT_ACTION = "app.pwhs.cartools.TEMPHUNT"
    }
}
