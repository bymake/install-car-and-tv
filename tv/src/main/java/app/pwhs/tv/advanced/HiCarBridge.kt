package app.pwhs.tv.advanced

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import io.github.gcbond.openhc.MainActivity
import io.github.gcbond.openhc.OpenHcApp
import io.github.gcbond.openhc.connection.ConnectionService
import io.github.gcbond.openhc.input.MediaKeys
import io.github.gcbond.openhc.wireless.WirelessService

/**
 * 华为 HiCar（内置 GGBondLab/OpenHC）总开关与车机按键桥接。
 *
 * OpenHC 原版只在比亚迪车机上适配了方向盘按键；本车机的按键由我们自己的
 * WheelKeyAccessibilityService / WheelMediaReceiver 拿到，所以这里把车机按键转成
 * 标准 KeyEvent 交给 OpenHC 的 MediaKeys.onWindowKey：
 *   - HiCar 已连接且手机协商好回控按键时，MediaKeys 返回 true，按键转给 HiCar 手机；
 *   - 未开启 HiCar / 尚未连接 / OpenHC 不吃这个键时，返回 false，继续走我们本地 MediaKeyDispatcher。
 */
object HiCarBridge {
    private const val TAG = "CarTools"

    private val main = Handler(Looper.getMainLooper())

    /** 与 OpenHC MediaKeyForwarder.KEY_CODES 一致的车机媒体键。 */
    private val MEDIA_KEY_CODES = setOf(
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_STOP,
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_REWIND,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
    )

    fun isEnabled(context: Context): Boolean = AdvancedPrefs.hiCarEnabled(context)

    /** 有线排障：把当前 USB 主机上枚举到的设备打到 logcat（tag=CarTools）。 */
    fun logUsbDevices(context: Context, reason: String) {
        runCatching {
            val usb = context.getSystemService(Context.USB_SERVICE) as? android.hardware.usb.UsbManager ?: return
            val list = usb.deviceList.values.toList()
            if (list.isEmpty()) {
                Log.i(TAG, "USB[$reason] 当前没有 USB 从设备")
                return
            }
            for (d in list) {
                Log.i(
                    TAG,
                    "USB[$reason] ${d.deviceName} " +
                        io.github.gcbond.openhc.platform.usb.UsbDescriber.summary(d) +
                        " mode=${io.github.gcbond.openhc.platform.usb.UsbDescriber.phoneMode(d)}",
                )
            }
        }.onFailure { Log.w(TAG, "USB[$reason] 枚举失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    fun isMediaKeyCode(keyCode: Int): Boolean = keyCode in MEDIA_KEY_CODES

    /**
     * 本车机 CarPlay/手机互联 USB 口对应 a600000.dwc3，默认 mode=usb 是 peripheral（从设备）。
     * OpenHC 有线 HiCar 需要车机做 USB 主机，所以通过车厂工程属性把 a600000 切到 host：
     *   persist.vendor.usb.carplay.switch.mode=host 会触发 init 的 setmode_host 服务。
     * 实测切换后 a600000 出现 xhci-hcd.0.auto（usb2/usb5），且不影响 IPv6 无线 adb。
     */
    fun applyUsbHostMode() {
        runCatching {
            execShell("setprop persist.vendor.usb.carplay.switch.mode host; setprop sys.usb.config host")
        }.onFailure { Log.w(TAG, "切换 USB 主机模式失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    /** 关闭 HiCar 时把车机 Type-C 口切回默认从设备模式（恢复 USB adb/原车 USB 模式）。 */
    fun restoreUsbDeviceMode() {
        runCatching {
            execShell("setprop persist.vendor.usb.carplay.switch.mode usb")
        }.onFailure { Log.w(TAG, "恢复 USB 从设备模式失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    /**
     * 开机广播里执行：
     * 1) 强制 adb 打开并走 TCP 5555（setprop service.adb.tcp.port=5555 + ctl.restart adbd，等同于 adb tcpip 5555）；
     *    persist.adb.tcp.port=5555 已经写死，重启后 adbd 会默认监听 5555；这里再做一次重启确保清理陈旧连接。
     * 2) HiCar 开启时把手机互联 USB 口切成 host，保证车机重启后仍能识别插线的华为手机。
     */
    fun prepareBootEnvironment(context: Context) {
        runCatching {
            android.provider.Settings.Global.putInt(
                context.applicationContext.contentResolver,
                android.provider.Settings.Global.ADB_ENABLED,
                1,
            )
        }.onFailure { Log.w(TAG, "开机设置 ADB_ENABLED 失败：${it.javaClass.simpleName}: ${it.message}") }
        runCatching {
            val host = if (AdvancedPrefs.hiCarEnabled(context)) {
                "setprop persist.vendor.usb.carplay.switch.mode host; setprop sys.usb.config host;"
            } else {
                ""
            }
            execShell("$host setprop persist.adb.tcp.port 5555; setprop service.adb.tcp.port 5555; setprop ctl.restart adbd")
            Log.i(TAG, "开机持久化：adb TCP 5555 已重启；HiCar=${AdvancedPrefs.hiCarEnabled(context)}")
        }.onFailure { Log.w(TAG, "开机持久化 adb/USB 失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun execShell(command: String) {
        val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        p.waitFor()
    }

    /** 打开内置 OpenHC（HiCar）连接界面：有线等插线 / 无线扫码连接。 */
    fun openUi(context: Context) {
        ensureOpenHcDefaults(context)
        applyUsbHostMode()
        runCatching {
            val intent = Intent(context.applicationContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.applicationContext.startActivity(intent)
        }.onFailure {
            Log.w(TAG, "打开 HiCar 界面失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 高级页打开 HiCar 开关：落盘 + 拉起保活 + 打开 OpenHC 连接界面。 */
    fun enable(context: Context) {
        AdvancedPrefs.setHiCarEnabled(context, true)
        ensureOpenHcDefaults(context)
        applyUsbHostMode()
        AdvancedPrefs.saveSyncStatus(context, "HiCar 已开启")
        runCatching { AdvancedKeepAliveService.start(context) }
            .onFailure { Log.w(TAG, "HiCar 开启时启动保活失败：${it.javaClass.simpleName}: ${it.message}") }
        openUi(context)
    }

    /**
     * 本车机自动化默认值：
     * - 车机蓝牙地址已由 OpenHC 自动从 Settings.Secure 读取，不再需要手填；
     * - 无线用 OpenHC 自动申请的「本地热点」（startLocalOnlyHotspot 自己拿到 SSID/密码/频段并生成二维码），
     *   所以关掉「只用数据线连接」和缺少名称/密码的「车机自带热点」试验模式；
     * - 手机蓝牙连上车机时自动回连（首次仍需手机扫一次二维码配对）。
     */
    fun ensureOpenHcDefaults(context: Context) {
        runCatching {
            val app = context.applicationContext
            val raw = app.getSharedPreferences("openhc-wireless", Context.MODE_PRIVATE)
            if (raw.getBoolean("cartools_automation_defaults_v2", false)) {
                // 已做过一次自动化默认值修正；只有在「车机自带热点」开着却没名称/密码时兜底回本地热点
                val prefs = io.github.gcbond.openhc.settings.WirelessPreferences(app)
                if (prefs.carHotspot && prefs.carHotspotSettings() == null) prefs.carHotspot = false
                return@runCatching
            }
            val prefs = io.github.gcbond.openhc.settings.WirelessPreferences(app)
            if (prefs.wiredOnly) prefs.wiredOnly = false
            if (prefs.carHotspot && prefs.carHotspotSettings() == null) prefs.carHotspot = false
            if (prefs.preferredConnection == io.github.gcbond.openhc.settings.WirelessPreferences.CONNECTION_WIRED) {
                prefs.preferredConnection = io.github.gcbond.openhc.settings.WirelessPreferences.CONNECTION_AUTO
            }
            prefs.connectOnBluetooth = true
            prefs.autoReconnect = true
            raw.edit().putBoolean("cartools_automation_defaults_v2", true).commit()
            Log.i(TAG, "已初始化 HiCar 无线默认配置：本地热点 / 自动回连 / 非仅数据线")
        }.onFailure {
            Log.w(TAG, "初始化 HiCar 无线默认配置失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 高级页关闭 HiCar 开关：停掉 OpenHC 有线/无线连接与前台服务；没有别的保活需求就一起停保活。 */
    fun disable(context: Context) {
        AdvancedPrefs.setHiCarEnabled(context, false)
        AdvancedPrefs.saveSyncStatus(context, "HiCar 已关闭")
        val app = context.applicationContext
        runCatching {
            (app as? OpenHcApp)?.let {
                it.connection.stop()
                it.wireless.stop()
            }
        }.onFailure { Log.w(TAG, "停止 HiCar 控制器失败：${it.javaClass.simpleName}: ${it.message}") }
        runCatching {
            app.stopService(Intent(app, ConnectionService::class.java))
            app.stopService(Intent(app, WirelessService::class.java))
        }.onFailure { Log.w(TAG, "停止 HiCar 服务失败：${it.javaClass.simpleName}: ${it.message}") }
        runCatching {
            if (!AdvancedPrefs.keepAliveNeeded(app)) AdvancedKeepAliveService.stop(app)
        }
        restoreUsbDeviceMode()
    }

    /**
     * 无障碍服务拿到的真实 KeyEvent（主线程）：HiCar 开着就交给 OpenHC。
     * 返回 true 表示 OpenHC 已吃掉（转给 HiCar 手机），调用方不要再走本地媒体派发。
     */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        return runCatching { MediaKeys.onWindowKey(event) }.getOrDefault(false)
    }

    /**
     * 广播通道没有 KeyEvent（只有 carplay_media_type=3/4），这里合成一对 DOWN/UP，
     * 按 OpenHC MediaKeyForwarder 的配对规则交给 MediaKeys；结果回调在主线程。
     */
    fun forwardMediaKeyAsync(context: Context, keyCode: Int, onResult: (Boolean) -> Unit) {
        val appContext = context.applicationContext
        if (!isEnabled(appContext) || !isMediaKeyCode(keyCode)) {
            onResult(false)
            return
        }
        main.post {
            if (!isEnabled(appContext)) {
                onResult(false)
                return@post
            }
            val now = SystemClock.uptimeMillis()
            val handled = runCatching {
                val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
                val handledDown = MediaKeys.onWindowKey(down)
                if (handledDown) {
                    val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
                    MediaKeys.onWindowKey(up)
                }
                handledDown
            }.getOrDefault(false)
            if (handled) {
                Log.i(TAG, "HiCar 接管方向盘媒体键 code=$keyCode")
            }
            onResult(handled)
        }
    }
}