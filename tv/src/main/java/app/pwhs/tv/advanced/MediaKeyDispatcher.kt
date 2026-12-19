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

    // ---- 后台播放切歌（1.15.24）：不拉起任何 Activity、不切前台 ----
    // 旧版在「后台无会话」时会 startActivity 把汽水音乐/抖音拉到前台再竖滑 → 用户明确不要切前台。
    // 现改为完全按 base.apk 的『不启动 Activity』思路：
    //   1. 直连活动媒体会话（getActiveSessions → MediaController.skipToNext/skipToPrevious）
    //   2. 直连之前抓到并缓存的 MediaController（抖音按 HOME 后会话掉出活动列表，但 binder 还活着）
    //   3. base.apk Auxio 分支同款：AudioManager.dispatchMediaKeyEvent(ACTION_DOWN/UP)
    //      由系统 AudioService 路由给当前媒体键会话（后台在播的播放器），不会改变前台窗口。
    private val SESSION_LOCK = Any()
    /** 抓到过的 MediaController（按包名缓存最后一次的活动会话控制器），后台兜底用。 */
    private val controllerCache = HashMap<String, MediaController>()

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
     * 1.15.24 起与方向盘广播走完全同一套通道，不再拉起播放器到前台。
     */
    fun dispatchFromUi(context: Context, direction: String): String {
        val app = context.applicationContext
        resetDebounce()
        return dispatchTypeChecked(app, typeFor(direction)).second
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

        // 6) 后台播放的三方播放器（汽水音乐 / 抖音 / 其它）：全程不拉起前台、不切窗口
        //    6a. 直连系统「活动媒体会话」：通过通知使用权拿到的 MediaController 直接
        //        transportControls.skipToNext()/skipToPrevious()（前台/后台一律有效，不注入按键）
        skipViaActiveSession(context, type)?.let { return true to it }

        //    6b. 直连缓存的 MediaController：例如抖音按 HOME 后其会话掉出活动列表，
        //        但 App 进程还在后台放音、binder 会话还活着，直接用之前缓存的 controller 切歌
        skipViaCachedSession(type)?.let { return true to it }

        //    6c. 抄 base.apk Auxio 分支的写法：AudioManager.dispatchMediaKeyEvent(DOWN/UP)，
        //        由系统 AudioService 按「媒体键会话」路由给后台正在放歌的播放器，
        //        不 startActivity、不改变当前前台窗口。
        dispatchSystemMediaKey(context, code)?.let { return true to it }

        // 7) 兜底：显式点名 Auxio 的 MediaButtonReceiver 发 ACTION_MEDIA_BUTTON，DOWN(0)/UP(1) 各一次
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
        val list = msm.getActiveSessions(listener).orEmpty()
        // 缓存 controller：会话之后从活动列表掉下去（如抖音按 HOME）时 6b 还能直连
        if (list.isNotEmpty()) {
            synchronized(SESSION_LOCK) {
                for (c in list) {
                    val pkg = c.packageName ?: continue
                    controllerCache[pkg] = c
                }
            }
        }
        list
    }.onFailure {
        Log.w(TAG, "读取活动媒体会话失败（通知使用权未开启？）：${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(emptyList())

    /** 会话状态是否允许接收 skipToNext/skipToPrevious（在播优先，暂停/跳转过渡也算可控）。 */
    private fun sessionControllable(state: Int?): Boolean = when (state) {
        null -> false
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_PAUSED,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
        -> true
        else -> false
    }

    private fun sessionRank(controller: MediaController): Int {
        val state = runCatching { controller.playbackState?.state }.getOrNull()
        val priority = SESSION_PRIORITY.indexOf(controller.packageName).let { if (it < 0) SESSION_PRIORITY.size + 1 else it }
        val stateRank = if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) 0 else 1
        return stateRank * 100 + priority
    }

    private fun skipWithController(controller: MediaController, type: Int, from: String): String? {
        val pkg = controller.packageName ?: return null
        val controls = controller.transportControls ?: return null
        val next = type == MEDIA_TYPE_NEXT
        val ok = runCatching {
            if (next) controls.skipToNext() else controls.skipToPrevious()
            true
        }.getOrDefault(false)
        Log.i(TAG, "session skip($from) pkg=$pkg next=$next ok=$ok")
        return if (ok) "$pkg 直连媒体会话" else null
    }

    /**
     * 6a. 直连活动媒体会话切歌（后台播放也可用，不拉起前台）。
     * 放宽状态过滤（1.15.24）：原来只认 state=3/6，实测部分播放器后台时上报 PAUSED/CONNECTING/NONE，
     * 导致掉到「拉起前台」分支；现在白名单包名 + 可控状态都尝试，在播的排最前。
     * 同时会把 controller 缓存下来供 6b 用。
     */
    private fun skipViaActiveSession(context: Context, type: Int): String? {
        val controllers = activeSessionControllers(context)
        if (controllers.isEmpty()) return null
        val candidates = controllers
            .filter { c -> c.packageName in SESSION_PRIORITY }
            .filter { c -> sessionControllable(runCatching { c.playbackState?.state }.getOrNull()) }
            .sortedBy { c -> sessionRank(c) }
        for (c in candidates) {
            skipWithController(c, type, "active")?.let { return it }
        }
        return null
    }

    /**
     * 6b. 用缓存的 MediaController 直连（不会启动 Activity）。
     * 典型场景：抖音在后台放音但会话已掉出 getActiveSessions 列表，其 MediaSession binder 仍活着。
     */
    private fun skipViaCachedSession(type: Int): String? {
        val cached: List<Pair<String, MediaController>> = synchronized(SESSION_LOCK) {
            controllerCache.entries
                .filter { it.key in SESSION_PRIORITY }
                .sortedBy { SESSION_PRIORITY.indexOf(it.key) }
                .map { it.key to it.value }
        }
        for ((pkg, c) in cached) {
            val state = runCatching { c.playbackState?.state }.getOrNull()
            if (state == null || state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_ERROR) {
                synchronized(SESSION_LOCK) { controllerCache.remove(pkg) }
                continue
            }
            skipWithController(c, type, "cached")?.let { return it }
        }
        return null
    }

    /**
     * 6c. base.apk 同款：AudioManager.dispatchMediaKeyEvent(DOWN/UP)。
     * 系统 AudioService 会把它派给当前「媒体键会话」（后台在播的播放器），不启动任何 Activity、不切前台。
     * 仅在有后台播放迹象时使用，避免没放歌时把系统默认播放器唤起来。
     */
    private fun dispatchSystemMediaKey(context: Context, code: Int): String? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val musicActive = runCatching { audio.isMusicActive }.getOrDefault(false)
        val lastPlayer = VisiblePackages.lastPlayer()
        val hasCached = synchronized(SESSION_LOCK) { controllerCache.keys.any { it == PKG_LUNA || it == PKG_DOUYIN } }
        val lastIsBgPlayer = lastPlayer == PKG_LUNA || lastPlayer == PKG_DOUYIN
        if (!musicActive && !hasCached && !lastIsBgPlayer) return null
        val ok = runCatching {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            true
        }.onFailure { Log.w(TAG, "AudioManager 媒体键派发失败：${it.message}") }.getOrDefault(false)
        if (!ok) return null
        Log.i(TAG, "system-media-key dispatch code=$code (musicActive=$musicActive lastPlayer=$lastPlayer cached=$hasCached)")
        return "系统媒体键会话（后台，不切前台）"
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

    private fun playerName(pkg: String): String = when (pkg) {
        PKG_LUNA -> "汽水音乐"
        PKG_DOUYIN -> "抖音"
        PKG_NETEASE_IOT -> "网易云"
        else -> pkg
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