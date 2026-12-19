package app.pwhs.tv.advanced

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 照 base.apk CabinInput.startLogWatch：监听车机系统日志里的方向盘按键回调
 *   onButtonClick: 188  → 微信键
 *   onButtonClick: 189  → 自定义键（189 映射）
 *
 * 现场车机的方向盘 189 键不一定作为 Android KeyEvent 189 送到无障碍服务，
 * 原车工具 base.apk 除了无障碍/onKeyEvent 外，还会常驻读 logcat 这一行拿到键值，
 * 再映射成 189 调用 onCabinKey。这里补齐同一条通道。
 *
 * 需要 android.permission.READ_LOGS（调试版可 adb shell pm grant 一次）。
 */
object CabinLogWatcher {

    private const val TAG = "CarTools"
    private const val MARKER_CUSTOM = "onButtonClick: 189"
    private const val MARKER_WECHAT = "onButtonClick: 188"

    private val lock = Any()
    @Volatile private var running = false
    private var process: Process? = null
    private var thread: Thread? = null
    private var appContext: Context? = null

    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            if (running) return
            running = true
            val granted = runCatching {
                app.checkSelfPermission(android.Manifest.permission.READ_LOGS) ==
                    PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            if (!granted) {
                Log.w(TAG, "车机日志按键监听：READ_LOGS 未授权（adb shell pm grant ${app.packageName} android.permission.READ_LOGS）")
            }
            val t = Thread({ watchLoop() }, "cabin-log-watch").apply { isDaemon = true }
            thread = t
            t.start()
            Log.i(TAG, "车机日志按键监听已启动：等待 $MARKER_WECHAT / $MARKER_CUSTOM")
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            runCatching { process?.destroy() }
            process = null
            thread?.interrupt()
            thread = null
        }
    }

    private fun watchLoop() {
        while (running) {
            runCatching {
                val p = ProcessBuilder("logcat", "-v", "brief", "-T", "0")
                    .redirectErrorStream(true)
                    .start()
                process = p
                BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { reader ->
                    while (running) {
                        val line = reader.readLine() ?: break
                        handleLine(line)
                    }
                }
            }.onFailure {
                Log.w(TAG, "车机日志按键监听异常：${it.javaClass.simpleName}: ${it.message}")
            }.also {
                runCatching { process?.destroy() }
                process = null
            }
            if (running) {
                runCatching { Thread.sleep(2000L) }
            }
        }
    }

    private fun handleLine(line: String) {
        // 避免把本应用自己的日志当成车机按键回调（日志里不能带完整标记，否则会自触发）
        if (line.contains("CarTools") || line.contains("CabinLog key=")) return
        // 与 base.apk CabinInput 一致：先判 188，再判 189
        val code = when {
            line.contains(MARKER_WECHAT) -> 188
            line.contains(MARKER_CUSTOM) -> 189
            else -> return
        }
        Log.i(TAG, "CabinLog key=$code")
        val app = appContext ?: return
        if (code == 189) {
            val msg = WheelCustomApp.triggerCustomKey(app, "cabin-log189")
            Log.i(TAG, msg)
            AdvancedPrefs.saveSyncStatus(app, msg)
        }
    }
}