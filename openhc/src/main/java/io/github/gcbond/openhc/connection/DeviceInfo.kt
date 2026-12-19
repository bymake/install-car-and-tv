package io.github.gcbond.openhc.connection

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import io.github.gcbond.openhc.platform.media.DisplayRefreshRate

/** 从系统读车机的蓝牙地址属性和屏幕参数。 */
internal object DeviceInfo {

    /**
     * 按顺序读系统属性 [BluetoothAddressPolicy.SYSTEM_PROPERTY_KEYS]，取第一个有效的地址，都读不到返回 null。
     * 系统属性的读取接口没有公开，只能反射。安卓 9 起非公开接口受限，这个接口属于允许调用、系统只记一行警告的那一类；
     * 将来的系统要是拦了，这里返回 null，退回手填地址。
     */
    @SuppressLint("PrivateApi")
    fun systemBluetoothAddress(context: Context? = null): String? {
        val fromProps = try {
            val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            BluetoothAddressPolicy.firstValid(BluetoothAddressPolicy.SYSTEM_PROPERTY_KEYS.map { get.invoke(null, it) as? String })
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: RuntimeException) {
            null
        }
        if (fromProps != null) return fromProps
        // 本车机（Android 11 / 福特游骑侠）：系统属性里没有蓝牙地址，但 Settings.Secure 的
        // bluetooth_address 保存着真实地址（adb shell settings get secure bluetooth_address 可读）。
        // 普通应用在 Android 11 上可直接读该设置；读不到（SecurityException 等）仍退回手填。
        if (context == null) return null
        val fromSettings = try {
            val raw = Settings.Secure.getString(context.applicationContext.contentResolver, "bluetooth_address")
            val normalized = BluetoothAddressPolicy.normalize(raw)
            android.util.Log.i("CarTools", "DeviceInfo bluetooth_address settings raw=$raw normalized=$normalized")
            normalized
        } catch (e: RuntimeException) {
            android.util.Log.w("CarTools", "DeviceInfo 读取 bluetooth_address 失败：${e.javaClass.simpleName}: ${e.message}")
            null
        }
        if (fromSettings != null) return fromSettings
        // 本车机 Android 11 对普通应用把 Settings.Secure.bluetooth_address 返回 null；
        // 应用已通过 adb 授予 DUMP 权限，可从 dumpsys bluetooth_manager 的地址行读取。
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", "dumpsys bluetooth_manager 2>/dev/null | grep -m 2 -i 'address:'"))
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            val match = Regex("[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}").find(text)
            val normalized = BluetoothAddressPolicy.normalize(match?.value)
            android.util.Log.i("CarTools", "DeviceInfo bluetooth_address dumpsys matched=${match?.value} normalized=$normalized")
            normalized
        } catch (e: Exception) {
            android.util.Log.w("CarTools", "DeviceInfo 读取 dumpsys 蓝牙地址失败：${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    /** 默认屏幕（车机主屏）的实际像素、DPI 和按刷新率算出的帧率。 */
    fun screen(context: Context): ScreenSpec {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        val size = Point()
        if (display != null) {
            // getRealSize/getRealMetrics 在安卓 12 被标为过时（新接口要界面 Context），但仍然返回整块屏幕的实际像素，
            // 应用 Context 上也能用。
            @Suppress("DEPRECATION")
            display.getRealSize(size)
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        }
        if (size.x <= 0 || size.y <= 0) {
            val fallback = context.resources.displayMetrics
            size.set(fallback.widthPixels, fallback.heightPixels)
            metrics.densityDpi = fallback.densityDpi
        }
        val dpi = if (metrics.densityDpi > 0) metrics.densityDpi else DisplayMetrics.DENSITY_DEFAULT
        return ScreenSpec(size.x, size.y, dpi, DisplayRefreshRate.declaredFps(context))
    }
}
