package app.pwhs.tv.advanced

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent

/**
 * 方向盘媒体键派发器 —— 1:1 照车机匣 base.apk 的
 * `com.example.cartools.automation.WheelMediaKeys.dispatch(Context, Int)` 复刻。
 *
 * 入口（车机广播）：com.ts.cockpit.carplay.action.media + extra carplay_media_type
 *   3 = 下一首 → KEYCODE_MEDIA_NEXT(87)
 *   4 = 上一首 → KEYCODE_MEDIA_PREVIOUS(88)
 *
 * dispatch 分支顺序（与 base 字节码逐条对应）：
 *   0. keyCode(type) == null → false
 *   1. MediaKeySetup.ensure(ctx)
 *   2. playing = isNeteasePlaying(ctx)；foreground = isNeteaseForeground(ctx)；useNetease = playing || foreground
 *   3. top = topPackage(ctx)（VisiblePackages.top() ?: ActivityManager.getRunningTasks(1)）
 *   4. useNetease → 发 hozon.intent.action.SWC_MEDIA_KEY，显式点名
 *      com.netease.cloudmusic.iot.mediacenter.MediaButtonEventReceiver，extra KeyEvent.keyCode=code，return true
 *   5. 抖音（top==抖音 或 VisiblePackages 含抖音）→ InputWatchService.swipeVertical(type==3)，成功 return true
 *      （现场加的那条：汽水音乐 com.luna.music 前台同样竖滑，位置放在抖音前，逻辑相同）
 *   6. AuxioPlayback.ensure(ctx)；isControllable() 且（top==Auxio 或 可见）→
 *      AudioManager.dispatchMediaKeyEvent(KeyEvent(0,code)) + KeyEvent(1,code)，return true
 *   7. AuxioPlayback.skip(type) 成功 → return true
 *   8. 兜底：对 org.oxycblt.auxio.debug / org.oxycblt.auxio.playback.service.MediaButtonReceiver
 *      发显式 ACTION_MEDIA_BUTTON 广播，KeyEvent(action,code) action=0 与 1 各一次，return true
 */
object MediaKeyDispatcher {

    private const val TAG = "CarTools"

    private val DEBOUNCE_LOCK = Any()
    private const val DEBOUNCE_MS = 800L
    @Volatile
    private var lastDirection: String = ""
    @Volatile
    private var lastDispatchAt: Long = 0L

    // ---- 车机广播入口常量 ----
    const val ACTION_CARPLAY_MEDIA = "com.ts.cockpit.carplay.action.media"
    const val EXTRA_CARPLAY_MEDIA_TYPE = "carplay_media_type"
    const val MEDIA_TYPE_NEXT = 3
    const val MEDIA_TYPE_PREVIOUS = 4
    const val ACTION_CARPLAY_MEDIA_FAST = "com.ts.cockpit.carplay.action.media.fast"
    const val ACTION_CARPLAY_SIRIKEY = "com.ts.cockpit.carplay.action.sirikey"
    const val EXTRA_CARPLAY_SIRIKEY_TYPE = "carplay_sirikey_type"

    // ---- WheelMediaKeys 常量（1:1） ----
    const val ACTION_SWC_MEDIA_KEY = "hozon.intent.action.SWC_MEDIA_KEY"
    const val PKG_NETEASE_IOT = "com.netease.cloudmusic.iot"
    const val NETEASE_RECEIVER = "com.netease.cloudmusic.iot.mediacenter.MediaButtonEventReceiver"
    const val NETEASE_KEY_EXTRA = "KeyEvent.keyCode"
    const val PKG_DOUYIN = "com.ss.android.ugc.aweme"
    const val PKG_LUNA = "com.luna.music"

    fun directionFor(carplayMediaType: Int): String? = when (carplayMediaType) {
        MEDIA_TYPE_NEXT -> "next"
        MEDIA_TYPE_PREVIOUS -> "previous"
        else -> null
    }

    fun keyCodeFor(direction: String): Int = when (direction) {
        "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
        "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        else -> throw IllegalArgumentException("未知的媒体方向参数：$direction")
    }

    private fun typeFor(direction: String): Int = when (direction) {
        "next" -> MEDIA_TYPE_NEXT
        "previous" -> MEDIA_TYPE_PREVIOUS
        else -> throw IllegalArgumentException("未知的媒体方向参数：$direction")
    }

    /** base: keyCode(type) —— 3→87、4→88，其它 null。 */
    private fun keyCode(type: Int): Int? = when (type) {
        MEDIA_TYPE_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
        MEDIA_TYPE_PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        else -> null
    }

    // ======================================================================
    // 对外 API（接收器 / 高级页按钮 / WebAPI 用，参数仍是 next|previous）
    // ======================================================================

    /**
     * 方向盘按键走的异步派发：同一次按键会被清单接收器和动态接收器各收一次
     * （前台态两者都派发），800ms 内同方向重复请求直接吞掉，避免一次按键跳两首。
     */
    fun dispatchAsync(context: Context, direction: String, onResult: (String) -> Unit) {
        val app = context.applicationContext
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
        val channel = runCatching { dispatch(app, direction) }.getOrElse { err ->
            Log.w(TAG, "媒体键派发异常：${err.message}")
            "派发失败：${err.message}"
        }
        onResult(channel)
    }

    /** 同步派发（返回实际走的通道说明，写 UI 状态 / 日志）。 */
    fun dispatch(context: Context, direction: String): String {
        val app = context.applicationContext
        return dispatchType(app, typeFor(direction))
    }

    // ======================================================================
    // 1:1 复刻 WheelMediaKeys.dispatch(Context, Int)
    // ======================================================================

    private fun dispatchType(context: Context, type: Int): String {
        val code = keyCode(type) ?: return "未知媒体类型 $type"

        // MediaKeySetup.ensure(ctx)
        MediaKeySetup.ensure(context)

        // playing / foreground / useNetease / top
        val playing = isNeteasePlaying(context)
        val foreground = isNeteaseForeground(context)
        val useNetease = preferNetease(playing, foreground)
        val top = topPackage(context)
        Log.i(TAG, "dispatch type=$type playing=$playing foreground=$foreground top=$top useNetease=$useNetease")

        // 1) 网易云 IoT：useNetease → neteaseSwcIntent → sendBroadcast → true
        if (useNetease) {
            val swc = neteaseSwcIntent(type) ?: return "未知媒体类型 $type"
            runCatching { context.sendBroadcast(swc) }
                .onFailure { Log.w(TAG, "网易云 SWC 广播失败：${it.message}") }
            return "网易云 IoT SWC 广播"
        }

        // 2) 汽水音乐前台（竖屏信息流）：车机现场实测它不吃媒体键，照 base 对抖音的竖滑处理
        if (top == PKG_LUNA || VisiblePackages.contains(PKG_LUNA)) {
            val next = type == MEDIA_TYPE_NEXT
            val swiped = WheelKeyAccessibilityService.swipeVertical(next)
            Log.i(TAG, "luna swipe next=$next ok=$swiped")
            if (swiped) return if (next) "汽水音乐上滑·下一首" else "汽水音乐下滑·上一首"
        }

        // 3) 抖音：top == 抖音 || VisiblePackages.contains(抖音) → swipeVertical(type == 3)
        if (top == PKG_DOUYIN || VisiblePackages.contains(PKG_DOUYIN)) {
            val next = type == MEDIA_TYPE_NEXT
            val swiped = WheelKeyAccessibilityService.swipeVertical(next)
            Log.i(TAG, "douyin swipe next=$next ok=$swiped")
            if (swiped) return if (next) "抖音上滑·下一个" else "抖音下滑·上一个"
        }

        // 4) Auxio（前台可控）：AuxioPlayback.ensure → isControllable && (top==Auxio || 可见)
        //    → AudioManager.dispatchMediaKeyEvent(KeyEvent(0, code)) + KeyEvent(1, code)
        AuxioPlayback.ensure(context)
        if (AuxioPlayback.isControllable() &&
            (top == AuxioPlayback.PACKAGE || VisiblePackages.contains(AuxioPlayback.PACKAGE))
        ) {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.dispatchMediaKeyEvent(KeyEvent(0, code))
            audio.dispatchMediaKeyEvent(KeyEvent(1, code))
            return "Auxio 媒体键"
        }

        // 5) Auxio 后台：走 MediaController 会话 skipToNext / skipToPrevious
        if (AuxioPlayback.skip(type)) {
            Log.i(TAG, "auxio skip via session type=$type")
            return "Auxio 会话"
        }

        // 6) 兜底：显式点名 Auxio 的 MediaButtonReceiver 发 ACTION_MEDIA_BUTTON，DOWN(0)/UP(1) 各一次
        for (action in intArrayOf(0, 1)) {
            runCatching {
                context.sendBroadcast(
                    Intent(Intent.ACTION_MEDIA_BUTTON)
                        .setClassName(AuxioPlayback.PACKAGE, AuxioPlayback.MEDIA_BUTTON_RECEIVER)
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, code)),
                )
            }
        }
        return "MEDIA_BUTTON 兜底"
    }

    // ---- WheelMediaKeys 的辅助方法（1:1） ----

    private fun installed(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)

    private fun isForeground(context: Context, packageName: String): Boolean =
        VisiblePackages.contains(packageName) || topPackage(context) == packageName

    private fun isNeteaseForeground(context: Context): Boolean = isForeground(context, PKG_NETEASE_IOT)

    private fun isNeteasePlaying(context: Context): Boolean {
        if (!installed(context, PKG_NETEASE_IOT)) return false
        NeteasePlayback.ensure(context)
        return NeteasePlayback.isPlaying()
    }

    private fun preferNetease(playing: Boolean, foreground: Boolean): Boolean = playing || foreground

    private fun neteaseSwcIntent(type: Int): Intent? {
        val code = keyCode(type) ?: return null
        return Intent(ACTION_SWC_MEDIA_KEY)
            .setClassName(PKG_NETEASE_IOT, NETEASE_RECEIVER)
            .putExtra(NETEASE_KEY_EXTRA, code)
    }

    private fun topPackage(context: Context): String? {
        VisiblePackages.top()?.let { return it }
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getRunningTasks(1).firstOrNull()?.topActivity?.packageName
        }.getOrNull()
    }
}