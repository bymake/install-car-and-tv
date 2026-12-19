package app.pwhs.tv.advanced

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机自启 / 应用更新后：只要高级页开启了后台保活就把前台服务拉起。
 *  注意：判定用 keepAliveNeeded——「接管媒体键」也算（默认开启），
 *  否则车机重启后没进程注册按键接收器，方向盘切歌会失效。 */
class AdvancedBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (AdvancedPrefs.keepAliveNeeded(context)) {
            AdvancedKeepAliveService.start(context)
        }
    }
}

/** 第 3 层：看门狗广播，每 10 分钟检查一次，服务不在就拉起。 */
class AdvancedWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (AdvancedPrefs.keepAliveNeeded(context)) {
            AdvancedKeepAliveService.start(context)
        }
    }
}