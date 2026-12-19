package app.pwhs.tv.advanced

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.service.media.MediaBrowserService
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * 直连媒体会话（照车机匣 v1.1.7 `automation/BrowserPlayback` 的做法实现）：
 *   PackageManager 查 android.media.browse.MediaBrowserService
 *   -> MediaBrowser 连上目标播放器 -> getSessionToken()
 *   -> MediaController -> TransportControls.skipToNext() / skipToPrevious()
 *
 * 优点：直接操作播放器的媒体会话，不往系统注入按键事件（符合现场要求）；
 *      也不需要 MEDIA_CONTENT_CONTROL 之类的签名权限（MediaBrowser 走的是播放器自己导出的浏览服务）。
 *
 * 只在本进程用，调用都在主线程（MediaBrowser/MediaController 要求有 Looper）。
 */
object MediaSessionBridge {

    private const val TAG = "CarTools"

    /**
     * 只认「正在播放」的会话（PlaybackState.STATE_PLAYING = 3）。
     *
     * 现场教训（1.14.5 装机实测）：原来把 2/3/6/8 都算可控，候选里还混进了
     * `com.allgo.mediabrowserservice`（车载另一套 media browser，state=2 暂停），
     * 结果按键被它"吃"掉——日志显示"直连会话切歌成功"，但汽水音乐的曲目纹丝不动。
     * 所以收紧成：白名单播放器 + 必须 state=3 才直连；否则放弃，交给系统媒体键通道。
     */
    private val PLAYING = 3

    /** 播放器白名单：先试车机常驻/第三方音乐，再试其它。 */
    private val PREFERRED = listOf(
        "com.luna.music",          // 汽水音乐
        "com.netease.cloudmusic",  // 网易云
        "com.netease.cloudmusic.iot",
        "com.tencent.qqmusiccar",
        "com.tencent.wecar",       // 腾讯随行（车机自带）
        "com.tencent.wecarflow",
        "com.kugou.android.auto",
        "cn.kuwo.kwmusiccar",
        "org.oxycblt.auxio",       // Auxio
        "com.apple.android.music",
    )

    private var browser: MediaBrowser? = null
    private var controller: MediaController? = null
    private var attemptSeq = 0

    /** 连不上浏览服务的包：60s 内不再浪费时间重试（汽水音乐就是这种，50ms 级跳过）。 */
    private val deadUntil = HashMap<String, Long>()

    /** 连得上但当时没在播的包：5s 内不再重连。 */
    private val idleUntil = HashMap<String, Long>()

    /** 单个候选的连接等待上限；短一点，方向盘按键要手感。 */
    private const val CONNECT_TIMEOUT_MS = 400L

    /**
     * 异步尝试直连会话切歌。
     * @param onResult 回调在主线程；非 null 表示成功（内容是命中的包名），null 表示所有候选都不可用。
     */
    fun tryDispatch(context: Context, direction: String, onResult: (String?) -> Unit) {
        val pkgs = orderedCandidates(context)
        Log.i(TAG, "直连会话候选：$pkgs")
        if (pkgs.isEmpty()) {
            onResult(null)
            return
        }
        val mySeq = ++attemptSeq
        attempt(context, direction, pkgs, 0, mySeq, onResult)
    }

    /** 暴露给“诊断”用：本机有哪些播放器提供浏览服务。 */
    fun browserPackages(context: Context): List<String> = orderedCandidates(context)

    private fun orderedCandidates(context: Context): List<String> {
        val pm = context.packageManager
        val intent = Intent(MediaBrowserService.SERVICE_INTERFACE)
        val found = runCatching { pm.queryIntentServices(intent, 0) }
            .getOrElse { emptyList() }
            .mapNotNull { it.serviceInfo?.packageName }
            .distinct()
        // 只留白名单：现场有过教训，随便挑一个"看起来在播"的浏览服务会把按键吞掉
        val now = System.currentTimeMillis()
        return PREFERRED.filter { it in found }
            .filter { (deadUntil[it] ?: 0L) < now && (idleUntil[it] ?: 0L) < now }
    }

    private fun serviceComponent(context: Context, pkg: String): ComponentName? = runCatching {
        val intent = Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(pkg)
        context.packageManager
            .queryIntentServices(intent, PackageManager.GET_RESOLVED_FILTER)
            .firstOrNull { it.serviceInfo?.exported == true }
            ?.serviceInfo
            ?.let { ComponentName(pkg, it.name) }
    }.getOrNull()

    private fun attempt(
        context: Context,
        direction: String,
        pkgs: List<String>,
        index: Int,
        mySeq: Int,
        onResult: (String?) -> Unit,
    ) {
        if (mySeq != attemptSeq) return // 已被更新的请求取代
        if (index >= pkgs.size) {
            onResult(null)
            return
        }
        val pkg = pkgs[index]
        val comp = serviceComponent(context, pkg)
        if (comp == null) {
            attempt(context, direction, pkgs, index + 1, mySeq, onResult)
            return
        }

        var settled = false
        fun settle(result: String?) {
            if (settled || mySeq != attemptSeq) return
            settled = true
            release()
            if (result != null) onResult(result) else attempt(context, direction, pkgs, index + 1, mySeq, onResult)
        }

        val callback = object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                val token = runCatching { browser?.sessionToken }.getOrNull()
                if (token == null) {
                    settle(null)
                    return
                }
                val c = MediaController(context, token)
                controller = c
                val state = c.playbackState?.state ?: 0
                Log.i(TAG, "$pkg 会话已连上，state=$state")
                if (state != PLAYING) {
                    Log.i(TAG, "$pkg 不在播放中（state=$state），不直连，交给系统媒体键通道")
                    idleUntil[pkg] = System.currentTimeMillis() + 30_000L
                    settle(null)
                    return
                }
                val controls = c.transportControls
                if (controls == null) {
                    settle(null)
                    return
                }
                runCatching {
                    if (direction == "next") controls.skipToNext() else controls.skipToPrevious()
                }.onSuccess {
                    Log.i(TAG, "$pkg 直连会话切歌成功（$direction）")
                    settle("$pkg 直连会话")
                }.onFailure {
                    Log.w(TAG, "$pkg 直连会话切歌失败：${it.message}")
                    settle(null)
                }
            }

            override fun onConnectionFailed() {
                Log.d(TAG, "$pkg 浏览服务连接失败")
                deadUntil[pkg] = System.currentTimeMillis() + 60_000L
                settle(null)
            }

            override fun onConnectionSuspended() {
                Log.d(TAG, "$pkg 浏览服务挂起")
                settle(null)
            }
        }

        release()
        browser = MediaBrowser(context, comp, callback, null)
        runCatching { browser?.connect() }.onFailure {
            Log.d(TAG, "$pkg connect 异常：${it.message}")
            settle(null)
            return
        }

        // 单个候选最多等 400ms，避免整条链路卡住广播；
        // 超时也记进 idle 缓存：车机上 com.tencent.wecar 的浏览服务既不回连上也不回失败，
        // 不缓存的话每次按键都要白等 400ms（现场手感直接变钝）。
        Handler(Looper.getMainLooper()).postDelayed({
            if (!settled) idleUntil[pkg] = System.currentTimeMillis() + 30_000L
            settle(null)
        }, CONNECT_TIMEOUT_MS)
    }

    private fun release() {
        runCatching { controller?.transportControls } // 触发一次无副作用访问，保持引用清晰
        runCatching { controller?.unregisterCallback(object : MediaController.Callback() {}) }
        controller = null
        runCatching { browser?.disconnect() }
        browser = null
    }
}
