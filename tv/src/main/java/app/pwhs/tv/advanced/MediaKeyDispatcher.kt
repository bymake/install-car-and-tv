package app.pwhs.tv.advanced

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import java.io.IOException

/**
 * 方向盘媒体键派发器（车机现场方案）。
 *
 * 触发源：车机广播 com.ts.cockpit.carplay.action.media + extra carplay_media_type
 *        3 = 下一首 -> KEYCODE_MEDIA_NEXT(87)
 *        4 = 上一首 -> KEYCODE_MEDIA_PREVIOUS(88)
 *
 * 分发顺序（命中即止，返回实际走的通道，便于 UI 显示与现场排查）：
 *  1. 网易云 IoT（com.netease.cloudmusic.iot）：直发 hozon.intent.action.SWC_MEDIA_KEY，带 KeyEvent
 *  2. 抖音（com.ss.android.ugc.aweme）：需无障碍手势上下滑，本 APK 未内置无障碍服务 -> 跳过并记录
 *  3. 媒体会话：AudioManager.dispatchMediaKeyEvent 派给“当前活动媒体会话”（汽水音乐等），不往系统输入注入
 *  4. 兜底：发 ACTION_MEDIA_BUTTON 广播（给注册了媒体键接收器的播放器）
 *
 * 说明：不做 root 的 input keyevent 注入（本机 su 需密码，现场已验证不可用）。
 */
object MediaKeyDispatcher {

    private const val TAG = "CarTools"

    private val DEBOUNCE_LOCK = Any()
    private const val DEBOUNCE_MS = 800L
    @Volatile
    private var lastDirection: String = ""
    @Volatile
    private var lastDispatchAt: Long = 0L

    const val ACTION_CARPLAY_MEDIA = "com.ts.cockpit.carplay.action.media"
    const val EXTRA_CARPLAY_MEDIA_TYPE = "carplay_media_type"
    const val MEDIA_TYPE_NEXT = 3
    const val MEDIA_TYPE_PREVIOUS = 4

    /** 长按上/下一曲（快进/快退）走这个 action，本 APK 先只记录，不抢动作。 */
    const val ACTION_CARPLAY_MEDIA_FAST = "com.ts.cockpit.carplay.action.media.fast"

    /** 语音键 / 自定义键（现场 188 微信键、189 自定义键的候选来源），extra 为 carplay_sirikey_type。 */
    const val ACTION_CARPLAY_SIRIKEY = "com.ts.cockpit.carplay.action.sirikey"
    const val EXTRA_CARPLAY_SIRIKEY_TYPE = "carplay_sirikey_type"

    const val ACTION_SWC_MEDIA_KEY = "hozon.intent.action.SWC_MEDIA_KEY"
    const val PKG_NETEASE_IOT = "com.netease.cloudmusic.iot"
    const val PKG_DOUYIN = "com.ss.android.ugc.aweme"

    fun directionFor(carplayMediaType: Int): String? = when (carplayMediaType) {
        MEDIA_TYPE_NEXT -> "next"
        MEDIA_TYPE_PREVIOUS -> "previous"
        else -> null
    }

    fun keyCodeFor(direction: String): Int = when (direction) {
        "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
        "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        else -> throw IOException("未知的媒体方向参数：$direction")
    }

    /**
     * 按现场约定顺序派发媒体键。
     * @return 实际使用的通道说明（写进 UI 提示 / 日志）
     */
    /**
     * 方向盘按键走的异步派发：优先「直连媒体会话」（照车机匣 BrowserPlayback 的做法），
     * 失败再退回同步兜底链路 [dispatch]。
     * @param onResult 在主线程回调，内容是实际走的通道说明。
     */
    fun dispatchAsync(context: Context, direction: String, onResult: (String) -> Unit) {
        val app = context.applicationContext

        // 同一次按键会被清单接收器和动态接收器各收一次（前台态两者都派发），
        // 800ms 内同方向重复请求直接吞掉，避免一次按键跳两首。
        val now = SystemClock.elapsedRealtime()
        synchronized(DEBOUNCE_LOCK) {
            if (direction == lastDirection && now - lastDispatchAt < DEBOUNCE_MS) {
                Log.d(TAG, "重复媒体键 $direction 已忽略（去抖）")
                onResult("重复按键已忽略")
                return
            }
            lastDirection = direction
            lastDispatchAt = now
        }

        // 1) 网易云 IoT：装了就直接走它的 SWC 私有广播（对方有 MediaButtonEventReceiver）
        if (isInstalled(app, PKG_NETEASE_IOT)) {
            if (sendNeteaseIot(app, keyCodeFor(direction))) {
                Log.i(TAG, "媒体键已投递网易云 IoT（$PKG_NETEASE_IOT）")
                onResult("网易云 IoT 广播")
                return
            }
        }

        // 2) 汽水音乐前台（竖屏信息流）：媒体键无效，照 base.apk 对抖音的做法用无障碍竖滑切歌。
        //    base.apk 的判定是"前台包名命中 或 可见包名命中"，这里以无障碍事件记到的前台包名为准。
        val top = WheelKeyAccessibilityService.lastTopPackage
        Log.i(TAG, "媒体键 $direction 派发前：前台包名=${top.ifBlank { "<未知>" }}")
        if (top.isNotEmpty() && top == WheelKeyAccessibilityService.PKG_LUNA) {
            val next = direction == "next"
            val ok = WheelKeyAccessibilityService.swipeVertical(next)
            Log.i(TAG, "汽水音乐竖滑 next=$next ok=$ok")
            if (ok) {
                onResult(if (next) "汽水音乐上滑·下一首" else "汽水音乐下滑·上一首")
                return
            }
        }

        // 3) 抖音：同样靠无障碍手势上下滑
        if (isInstalled(app, PKG_DOUYIN)) {
            Log.i(TAG, "检测到抖音但当前不在前台，跳过该通道")
        }

        // 3) 直连媒体会话（MediaBrowser -> MediaController -> TransportControls）
        MediaSessionBridge.tryDispatch(app, direction) { hit ->
            if (hit != null) {
                Log.i(TAG, "媒体键 $direction 直连会话成功：$hit")
                onResult(hit)
                return@tryDispatch
            }
            // 4/5) 直连不可用 -> 原有的会话派发 / MEDIA_BUTTON 广播兜底
            val channel = runCatching { dispatch(app, direction) }.getOrElse { err ->
                Log.w(TAG, "兜底派发失败：${err.message}")
                "派发失败：${err.message}"
            }
            onResult(channel)
        }
    }

    /**
     * 同步兜底派发（也用于高级页手动按钮 / 服务端 action）。
     * 顺序：活动媒体会话 -> MEDIA_BUTTON 广播。
     */
    fun dispatch(context: Context, direction: String): String {
        val keyCode = keyCodeFor(direction)
        val app = context.applicationContext

        // 1) 网易云 IoT
        if (isInstalled(app, PKG_NETEASE_IOT)) {
            if (sendNeteaseIot(app, keyCode)) {
                Log.i(TAG, "媒体键 $keyCode 已投递网易云 IoT（$PKG_NETEASE_IOT）")
                return "网易云 IoT 广播"
            }
        }

        // 2) 抖音：上下滑依赖无障碍手势，本 APK 未内置无障碍服务
        if (isInstalled(app, PKG_DOUYIN)) {
            Log.i(TAG, "检测到抖音但未启用无障碍手势，跳过该通道")
        }

        // 3) 活动媒体会话（汽水音乐 / 车机自带播放器）
        val audioResult = runCatching { dispatchToActiveSession(app, keyCode) }
        if (audioResult.isSuccess) {
            Log.i(TAG, "媒体键 $keyCode 已派发活动媒体会话")
            return "活动媒体会话"
        }
        Log.w(TAG, "活动媒体会话派发失败：${audioResult.exceptionOrNull()?.message}")

        // 4) 兜底 MEDIA_BUTTON 广播
        if (sendMediaButtonBroadcast(app, keyCode)) {
            Log.i(TAG, "媒体键 $keyCode 已发 ACTION_MEDIA_BUTTON 广播")
            return "MEDIA_BUTTON 广播"
        }

        throw IOException("媒体键 $keyCode 派发失败：所有通道均不可用")
    }

    private fun isInstalled(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    /** 网易云 IoT：SWC 私有广播，带完整 KeyEvent，同时带 keyCode 便于对方按需读取。 */
    private fun sendNeteaseIot(context: Context, keyCode: Int): Boolean = runCatching {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        val intent = Intent(ACTION_SWC_MEDIA_KEY).apply {
            setPackage(PKG_NETEASE_IOT)
            putExtra(Intent.EXTRA_KEY_EVENT, down)
            putExtra("keyCode", keyCode)
            putExtra("key_code", keyCode)
            putExtra("action", KeyEvent.ACTION_DOWN)
        }
        context.sendBroadcast(intent)
        val intentUp = Intent(ACTION_SWC_MEDIA_KEY).apply {
            setPackage(PKG_NETEASE_IOT)
            putExtra(Intent.EXTRA_KEY_EVENT, up)
            putExtra("keyCode", keyCode)
            putExtra("key_code", keyCode)
            putExtra("action", KeyEvent.ACTION_UP)
        }
        context.sendBroadcast(intentUp)
        true
    }.getOrElse {
        Log.w(TAG, "投递网易云 IoT 广播失败：${it.message}")
        false
    }

    /** 派给当前活动媒体会话（AudioManager 走 MediaSession 路由，不注入系统输入）。 */
    private fun dispatchToActiveSession(context: Context, keyCode: Int) {
        val audio = context.getSystemService(AudioManager::class.java)
            ?: throw IOException("系统音频服务不可用")
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    /** 兜底：显式发给常见播放器 + 隐式 ACTION_MEDIA_BUTTON。 */
    private fun sendMediaButtonBroadcast(context: Context, keyCode: Int): Boolean {
        val targets = listOf(
            "com.auxio",
            "com.luna.music",
            "com.netease.cloudmusic",
            "com.visteon.txzing.media",
        )
        var sent = false
        try {
            val now = SystemClock.uptimeMillis()
            for (pkg in targets) {
                if (!isInstalled(context, pkg)) continue
                val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    setPackage(pkg)
                    putExtra(
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0),
                    )
                }
                context.sendBroadcast(intent)
                sent = true
            }
            if (!sent) {
                context.sendBroadcast(
                    Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent(
                            SystemClock.uptimeMillis(),
                            SystemClock.uptimeMillis(),
                            KeyEvent.ACTION_DOWN,
                            keyCode,
                            0,
                        ),
                    ),
                )
                sent = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "MEDIA_BUTTON 广播失败：${e.message}")
        }
        return sent
    }
}
