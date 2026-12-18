package app.pwhs.tv.advanced

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机自启 / 应用更新后：只要高级页开启了后台保活就拉起前台服务。 */
class AdvancedBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (AdvancedPrefs.anyEnabled(context)) {
            AdvancedKeepAliveService.start(context)
        }
    }
}

/** 第 3 层：看门狗广播，每 10 分钟检查一次，服务不在就拉起。 */
class AdvancedWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (AdvancedPrefs.anyEnabled(context)) {
            AdvancedKeepAliveService.start(context)
        }
    }
}