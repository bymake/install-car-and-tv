package app.pwhs.tv.advanced

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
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

    // ---- 第 7 步「后台无会话播放器：拉起前台 → 竖滑」的异步等待 ----
    // 不能在 onReceive（主线程）里 sleep 等抖音冷启动：本进程的无障碍服务回调（前台窗口变化）也跑在
    // 主线程上，阻塞主线程会让 a11y 事件一直排队 → VisiblePackages.top() 停在旧值，实测每次都是等到
    // 超时后 20ms 事件才到。所以改为：拉起播放器后立即返回，用 Handler 轮询 top，等它真正到前台再竖滑。
    private const val BG_LAUNCH_TIMEOUT_MS = 10000L
    private const val BG_SWIPE_SETTLE_MS = 350L
    private val MAIN_HANDLER by lazy { Handler(Looper.getMainLooper()) }
    private class PendingBgSwipe(val context: Context, val pkg: String, val type: Int, val startedAt: Long)
    @Volatile
    private var pendingBgSwipe: PendingBgSwipe? = null

    private val bgSwipePoll = object : Runnable {
        override fun run() {
            val p = pendingBgSwipe ?: return
            val top = topPackage(p.context)
            if (isForegroundPlayer(p.context, top, p.pkg)) {
                pendingBgSwipe = null
                Log.i(TAG, "bg-player ${p.pkg} 已回到前台（top=$top），${BG_SWIPE_SETTLE_MS}ms 后竖滑")
                MAIN_HANDLER.postDelayed({ doBgSwipe(p) }, BG_SWIPE_SETTLE_MS)
                return
            }
            if (SystemClock.elapsedRealtime() - p.startedAt > BG_LAUNCH_TIMEOUT_MS) {
                pendingBgSwipe = null
                Log.w(TAG, "bg-player 拉起 ${p.pkg} 未回到前台（top=$top）")
                return
            }
            MAIN_HANDLER.postDelayed(this, 120L)
        }
    }

    private fun doBgSwipe(p: PendingBgSwipe) {
        val next = p.type == MEDIA_TYPE_NEXT
        val swiped = WheelKeyAccessibilityService.swipeVertical(next)
        Log.i(TAG, "bg-launch swipe pkg=${p.pkg} next=$next ok=$swiped")
        val channel = if (swiped) {
            "拉起${playerName(p.pkg)}后竖滑·${if (next) "下一首" else "上一首"}"
        } else {
            "拉起${playerName(p.pkg)}后竖滑失败"
        }
        val direction = if (next) "next" else "previous"
        Log.i(TAG, "方向盘媒体键 $direction -> $channel")
        runCatching { AdvancedPrefs.saveSyncStatus(p.context, "方向盘媒体键 $direction · $channel") }
        synchronized(DEBOUNCE_LOCK) { lastDispatchAt = SystemClock.elapsedRealtime() }
    }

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
    const val PKG_SYSTEMUI = "com.android.systemui"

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
        // 派发完成后再刷新一次时间戳：兜底通道"拉起前台 + 竖滑"要 2~3 秒，期间排队在同进程主线程上的
        // 第二个接收器（清单接收器 + 无障碍动态接收器各收一次）会在本次返回后才执行，若不刷新会被
        // 误当成新按键再滑一次（跳两首）。
        synchronized(DEBOUNCE_LOCK) {
            lastDispatchAt = SystemClock.elapsedRealtime()
        }
        onResult(channel)
    }

    /** 清掉 800ms 去抖状态（开关切换 / 高级页按钮点击时调用，避免"刚按过就被吞"）。 */
    fun resetDebounce() {
        synchronized(DEBOUNCE_LOCK) {
            lastDirection = ""
            lastDispatchAt = 0L
        }
    }

    /** 同步派发（返回实际走的通道说明，写 UI 状态 / 日志）。 */
    fun dispatch(context: Context, direction: String): String {
        val app = context.applicationContext
        return dispatchTypeChecked(app, typeFor(direction)).second
    }

    /**
     * 高级页「上一首 / 下一首」按钮专用（用户手动点的测试按钮）。
     *
     * 现场问题：点按钮时前台就是本 App 自己，竖滑手势落不到播放器窗口上，
     * VisiblePackages 里也没有汽水音乐/抖音 → 所有分支落空 → 看起来"按钮无效"。
     * 这里在常规派发没命中时，把最近在前台的播放器（或已安装的汽水音乐/抖音）拉到前台，
     * 等它成为前台窗口后再派发一次（与方向盘广播走同一套 channel）。
     */
    fun dispatchFromUi(context: Context, direction: String): String {
        val app = context.applicationContext
        val type = typeFor(direction)
        resetDebounce()
        val first = dispatchTypeChecked(app, type)
        if (first.first) return first.second

        val player = candidatePlayer(app) ?: return first.second
        Log.i(TAG, "UI 按钮派发未命中（${first.second}），拉起前台播放器 $player 后重试")
        if (!launchToFront(app, player)) return first.second
        val ready = waitForForeground(app, player, 3000L)
        Log.i(TAG, "UI 按钮派发：$player 回到前台=$ready top=${topPackage(app)}")
        if (!ready) return "已尝试拉起 $player 但未回到前台"
        // 等播放器首帧/信息流稳定，否则手势落在启动过渡画面上
        SystemClock.sleep(350L)
        val second = dispatchTypeChecked(app, type)
        return if (second.first) "${second.second}（已切到 ${playerName(player)}）" else second.second
    }

    // ======================================================================
    // 1:1 复刻 WheelMediaKeys.dispatch(Context, Int)（返回 handled + 通道说明）
    // ======================================================================

    private fun dispatchTypeChecked(context: Context, type: Int): Pair<Boolean, String> {
        val code = keyCode(type) ?: return false to "未知媒体类型 $type"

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
            val swc = neteaseSwcIntent(type) ?: return false to "未知媒体类型 $type"
            runCatching { context.sendBroadcast(swc) }
                .onFailure { Log.w(TAG, "网易云 SWC 广播失败：${it.message}") }
            return true to "网易云 IoT SWC 广播"
        }

        // 2) 汽水音乐前台（竖屏信息流）：车机现场实测它不吃媒体键，照 base 对抖音的竖滑处理
        if (isForegroundPlayer(context, top, PKG_LUNA)) {
            val next = type == MEDIA_TYPE_NEXT
            val swiped = WheelKeyAccessibilityService.swipeVertical(next)
            Log.i(TAG, "luna swipe next=$next ok=$swiped")
            if (swiped) return true to if (next) "汽水音乐上滑·下一首" else "汽水音乐下滑·上一首"
        }

        // 3) 抖音：top == 抖音 || VisiblePackages.contains(抖音) → swipeVertical(type == 3)
        if (isForegroundPlayer(context, top, PKG_DOUYIN)) {
            val next = type == MEDIA_TYPE_NEXT
            val swiped = WheelKeyAccessibilityService.swipeVertical(next)
            Log.i(TAG, "douyin swipe next=$next ok=$swiped")
            if (swiped) return true to if (next) "抖音上滑·下一个" else "抖音下滑·上一个"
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
            return true to "Auxio 媒体键"
        }

        // 5) Auxio 后台：走 MediaController 会话 skipToNext / skipToPrevious
        if (AuxioPlayback.skip(type)) {
            Log.i(TAG, "auxio skip via session type=$type")
            return true to "Auxio 会话"
        }

        // 6) 后台播放的三方播放器（汽水音乐 / 抖音 / 其它）：直连系统「活动媒体会话」切歌
        //    车机 MediaSessionService 里记着当前媒体键会话（dumpsys media_session:
        //    "Media button session is com.luna.music/Tag"）。前台的竖滑手势落不到后台窗口上，
        //    但通过「通知使用权」授权 MediaSessionManager.getActiveSessions(ComponentName)
        //    拿到的 MediaController 可以直接 transportControls.skipToNext()/skipToPrevious()，
        //    前台/后台播放（桌面、导航、本 App 在最前）一律有效，且不往系统注入按键事件。
        skipViaActiveSession(context, type)?.let { return true to it }

        // 7) 后台在播、但已经拿不到 MediaSession 的播放器（实测抖音按 HOME 后仍持有音频焦点、
        //    AudioTrack=started 继续出声，但它的 MediaSession 已从 MediaSessionService 里消失 →
        //    上一条会话通道看不到它，竖滑又只对前台窗口有效）：
        //    此时 AudioManager.isMusicActive()=true 但没有任何在播会话 → 取"最近在前台的播放器"
        //    （没有记录时退回抖音）把它拉到前台 → 等它成为 top → 竖滑上/下滑切视频。
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val musicActive = runCatching { audio?.isMusicActive == true }.getOrDefault(false)
        // 注意：这台车机的 AudioService 对 isMusicActive() 回报不可靠（播放中 mMusicActiveMs 仍是 0），
        // 所以再加一条"最近在前台过的播放器"记忆作为触发条件（进程活着期间一直有效）。
        val lastPlayer = VisiblePackages.lastPlayer()
        if (musicActive || lastPlayer != null) {
            val bgAudioPkg = listOfNotNull(lastPlayer, PKG_DOUYIN)
                .firstOrNull { it in SESSION_PRIORITY && installed(context, it) }
            if (bgAudioPkg != null) {
                if (pendingBgSwipe != null) {
                    Log.d(TAG, "bg-player 已在等待 ${pendingBgSwipe?.pkg} 回前台，本次忽略")
                    return true to "正在拉起播放器切歌…"
                }
                Log.i(TAG, "bg-player no-session pkg=$bgAudioPkg (musicActive=$musicActive lastPlayer=$lastPlayer) -> 拉起前台后竖滑")
                if (launchToFront(context, bgAudioPkg)) {
                    // 抖音被 HOME 后在后台，冷启动回前台实测 2.6s~5s（先起 SplashActivity）；异步轮询等它到前台
                    pendingBgSwipe = PendingBgSwipe(context.applicationContext, bgAudioPkg, type, SystemClock.elapsedRealtime())
                    MAIN_HANDLER.post(bgSwipePoll)
                    return true to "拉起${playerName(bgAudioPkg)}后竖滑·${if (type == MEDIA_TYPE_NEXT) "下一首" else "上一首"}"
                }
            }
        }

        // 8) 兜底：显式点名 Auxio 的 MediaButtonReceiver 发 ACTION_MEDIA_BUTTON，DOWN(0)/UP(1) 各一次
        for (action in intArrayOf(0, 1)) {
            runCatching {
                context.sendBroadcast(
                    Intent(Intent.ACTION_MEDIA_BUTTON)
                        .setClassName(AuxioPlayback.PACKAGE, AuxioPlayback.MEDIA_BUTTON_RECEIVER)
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, code)),
                )
            }
        }
        val handled = installed(context, AuxioPlayback.PACKAGE)
        return handled to if (handled) "MEDIA_BUTTON 兜底" else "未找到可用通道（前台=$top）"
    }

    // ---- WheelMediaKeys 的辅助方法（1:1） ----

    /** 活动媒体会话的白名单优先级（车机常见播放器；不在表里的在播会话排在最后也会被尝试）。 */
    private val SESSION_PRIORITY = listOf(
        PKG_LUNA, PKG_DOUYIN, PKG_NETEASE_IOT, "com.netease.cloudmusic",
        "com.tencent.qqmusiccar", "com.tencent.qqmusic",
        "com.kugou.android.auto", "com.kugou.android",
        "cn.kuwo.kwmusiccar", "cn.kuwo.player",
        "com.ximalaya.ting.android.car", "com.ximalaya.ting.android",
        "com.bilibili.bilithings", "com.apple.android.music", AuxioPlayback.PACKAGE,
    )

    private fun activeSessionControllers(context: Context): List<MediaController> = runCatching {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return emptyList()
        val listener = ComponentName(context, CarToolsNotificationListener::class.java)
        msm.getActiveSessions(listener).orEmpty()
    }.onFailure {
        Log.w(TAG, "读取活动媒体会话失败（通知使用权未开启？）：${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(emptyList())

    /**
     * 直连「正在播放（state=3）」的活动媒体会话切歌（后台播放也可用）。
     * 命中返回通道说明；没有可用的在播会话返回 null（继续走后面的兜底分支）。
     */
    private fun skipViaActiveSession(context: Context, type: Int): String? {
        val playing = activeSessionControllers(context).filter { c ->
            val st = runCatching { c.playbackState?.state }.getOrNull()
            st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
        }
        if (playing.isEmpty()) return null
        val ranked = playing.sortedBy { c ->
            val i = SESSION_PRIORITY.indexOf(c.packageName)
            if (i < 0) SESSION_PRIORITY.size else i
        }
        for (c in ranked) {
            val pkg = c.packageName ?: continue
            val controls = c.transportControls ?: continue
            val next = type == MEDIA_TYPE_NEXT
            val ok = runCatching {
                if (next) controls.skipToNext() else controls.skipToPrevious()
                true
            }.getOrDefault(false)
            Log.i(TAG, "active-session skip pkg=$pkg next=$next ok=$ok")
            if (ok) return "$pkg 直连媒体会话"
        }
        return null
    }

    private fun installed(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)

    /** 刚刚切前台不久（ms）：播放器切前台瞬间可能被 systemui 的窗口事件把 top 冲掉，用这段时间的记忆兜住。 */
    private const val RECENT_FOREGROUND_MS = 5000L

    /**
     * 目标播放器是否真的在最前台。
     * top 已知时以 top 为准（避免"可见集合里有、但其实不在前台"时把竖滑手势滑到别的 App 上）；
     * top 未知/是状态栏（systemui）时退回可见集合判断（base 原逻辑）+ 最近 5 秒的前台记忆。
     */
    private fun isForegroundPlayer(context: Context, top: String?, pkg: String): Boolean = when {
        top == pkg -> true
        top.isNullOrEmpty() || top == PKG_SYSTEMUI ->
            VisiblePackages.contains(pkg) || VisiblePackages.recentlyTop(pkg, RECENT_FOREGROUND_MS)
        else -> false
    }

    /** 高级页按钮兜底用的候选播放器：最近前台播放器 → 汽水音乐 → 抖音 → 网易云。 */
    private fun candidatePlayer(context: Context): String? {
        val order = listOfNotNull(VisiblePackages.lastPlayer(), PKG_LUNA, PKG_DOUYIN, PKG_NETEASE_IOT).distinct()
        return order.firstOrNull { installed(context, it) }
    }

    private fun playerName(pkg: String): String = when (pkg) {
        PKG_LUNA -> "汽水音乐"
        PKG_DOUYIN -> "抖音"
        PKG_NETEASE_IOT -> "网易云"
        else -> pkg
    }

    private fun launchToFront(context: Context, pkg: String): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        context.startActivity(intent)
        true
    }.onFailure { Log.w(TAG, "拉起 $pkg 失败：${it.message}") }.getOrDefault(false)

    private fun waitForForeground(context: Context, pkg: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (isForegroundPlayer(context, topPackage(context), pkg)) return true
            SystemClock.sleep(120L)
        }
        return isForegroundPlayer(context, topPackage(context), pkg)
    }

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