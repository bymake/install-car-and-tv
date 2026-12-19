package app.pwhs.tv.advanced

import android.service.notification.NotificationListenerService
import android.util.Log

/**
 * 通知使用权监听（只为了拿到 MediaSessionManager.getActiveSessions 的授权）。
 *
 * 背景：车机上方向盘媒体键只发 `com.ts.cockpit.carplay.action.media` 广播（见 WheelMediaReceiver），
 * 车机匣 base.apk 的做法是：
 *   - 网易云在播 → 点名发 SWC 广播给它的 MediaButtonEventReceiver
 *   - 抖音 / 汽水音乐在前台 → 无障碍竖滑
 *   - Auxio → 媒体键 / 会话 / MEDIA_BUTTON 广播
 * 但 汽水音乐 / 抖音 在 **后台播放** 时（前台是桌面/导航/本 App）：
 *   竖滑手势落不到播放器窗口上，车机也不给第三方发 KeyEvent。
 * 系统里真正"当前在放的那家"记在 MediaSessionService 里（dumpsys:
 *   `Media button session is com.luna.music/Tag`）。
 * Android 只允许两类应用读取活动会话：MEDIA_CONTENT_CONTROL 权限（系统签名）或
 * 「已启用的通知使用权监听器」。我们只能走后一条：声明本 NotificationListenerService，
 * 用户在 设置→通知使用权 里勾选一次（或 adb 写入 enabled_notification_listeners）后，
 * `MediaSessionManager.getActiveSessions(ComponentName)` 就会返回各播放器的 MediaController，
 * 可直接 transportControls.skipToNext()/skipToPrevious() —— 前台/后台播放一律有效，
 * 且属于"直连媒体会话"，不向系统注入按键事件。
 */
class CarToolsNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        Log.i(TAG, "通知使用权监听已连接（可读取活动媒体会话）")
    }

    override fun onListenerDisconnected() {
        connected = false
        Log.i(TAG, "通知使用权监听已断开")
        super.onListenerDisconnected()
    }

    companion object {
        private const val TAG = "CarTools"

        @Volatile
        var connected: Boolean = false
            private set
    }
}