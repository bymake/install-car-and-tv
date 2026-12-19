package app.pwhs.tv.advanced

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机自启 / 应用更新后：只要高级页开启了后台保活就把前台服务拉起。
 *  1:1 照 base.apk BootReceiver 的 action 集合：
 *    BOOT_COMPLETED / LOCKED_BOOT_COMPLETED / QUICKBOOT_POWERON / MY_PACKAGE_REPLACED
 *  注意：判定用 keepAliveNeeded——「接管媒体键」也算（默认开启），
 *  否则车机重启后没进程注册按键接收器，方向盘切歌会失效（无需手动打开 App）。 */
class AdvancedBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in BOOT_ACTIONS) return
        // 03 自启动：仅在真正的开机事件里启动选定应用，应用升级后不抢前台
        if (action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { HiCarBridge.prepareBootEnvironment(context) }
                .onFailure { android.util.Log.w("CarTools", "开机持久化处理失败：${it.javaClass.simpleName}: ${it.message}") }
            runCatching {
                val msg = WheelCustomApp.triggerAutoStart(context, "boot")
                AdvancedPrefs.saveSyncStatus(context, msg)
            }
        }
        if (AdvancedPrefs.keepAliveNeeded(context)) {
            AdvancedKeepAliveService.start(context)
        }
    }

    companion object {
        val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.LOCKED_BOOT_COMPLETED",
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}

/** 第 3 层：看门狗广播，每 10 分钟检查一次，服务不在就拉起（照 base 的 WatchdogReceiver）。 */
class AdvancedWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (AdvancedPrefs.keepAliveNeeded(context)) {
            AdvancedKeepAliveService.start(context)
        }
    }
}