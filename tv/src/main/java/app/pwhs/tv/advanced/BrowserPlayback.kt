package app.pwhs.tv.advanced

import android.content.ComponentName
import android.content.Context
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * 1:1 照车机匣 base.apk 的 `com.example.cartools.automation.BrowserPlayback`（BrowserPlayback.kt）复刻。
 *
 * 用 MediaBrowser 连目标播放器导出的浏览服务 → 拿到 sessionToken → MediaController：
 *  - `applyState(state)`：state==3(PLAYING) → playing=true；state 属于 2/3/6/8 → controllable=true；
 *  - `skip(type)`：3 → skipToNext()，4 → skipToPrevious()；
 *  - `stop()`：清 controller / 断 browser / 状态清零。
 */
class BrowserPlayback(
    private val packageName: String,
    private val serviceClass: String,
    private val tag: String,
) {
    private val main = Handler(Looper.getMainLooper())

    private var browser: MediaBrowser? = null
    private var controller: MediaController? = null
    private var connected = false
    private var playing = false
    private var controllable = false

    fun ensure(context: Context) {
        if (browser != null) return
        // base：getPackageInfo(packageName, 0) 抛异常（没装）→ 直接 return，不建 MediaBrowser
        val installed = runCatching { context.packageManager.getPackageInfo(packageName, 0) }
        if (installed.isFailure) return

        val app = context.applicationContext
        val component = ComponentName(packageName, serviceClass)
        val next = MediaBrowser(
            app,
            component,
            object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    connected = true
                    val token = browser?.sessionToken
                    if (token == null) {
                        playing = false
                        Log.d(tag, "connected but no session token")
                        return
                    }
                    val media = MediaController(app, token)
                    controller = media
                    applyState(media.playbackState)
                    media.registerCallback(
                        object : MediaController.Callback() {
                            override fun onPlaybackStateChanged(state: PlaybackState?) {
                                applyState(state)
                            }
                        },
                        main,
                    )
                    Log.d(tag, "connected playing=$playing state=${media.playbackState?.state}")
                }

                override fun onConnectionFailed() {
                    connected = false
                    playing = false
                    controllable = false
                    controller = null
                    browser = null
                    Log.d(tag, "connection failed")
                }

                override fun onConnectionSuspended() {
                    connected = false
                    playing = false
                    controllable = false
                    controller = null
                    Log.d(tag, "suspended")
                }
            },
            null as Bundle?,
        )
        browser = next
        val result = runCatching { next.connect() }
        result.exceptionOrNull()?.let { e ->
            browser = null
            Log.d(tag, "connect error: ${e.message}")
        }
    }

    private fun applyState(state: PlaybackState?) {
        val value = state?.state ?: 0
        playing = value == PlaybackState.STATE_PLAYING // 3
        controllable = value == PlaybackState.STATE_PLAYING || // 3
            value == PlaybackState.STATE_PAUSED ||            // 2
            value == PlaybackState.STATE_BUFFERING ||         // 6
            value == PlaybackState.STATE_CONNECTING           // 8
    }

    fun isConnected(): Boolean = connected

    fun isControllable(): Boolean = controllable

    fun isPlaying(): Boolean = playing

    /** 3 → skipToNext()，4 → skipToPrevious()；其它 / 无 controller / 无 transportControls → false。 */
    fun skip(type: Int): Boolean {
        val media = controller ?: return false
        val result = runCatching {
            val controls = media.transportControls ?: return false
            when (type) {
                3 -> controls.skipToNext()
                4 -> controls.skipToPrevious()
                else -> return false
            }
            true
        }
        return result.getOrDefault(false)
    }

    fun stop() {
        controller = null
        runCatching { browser?.disconnect() }
        browser = null
        connected = false
        playing = false
        controllable = false
    }
}

/**
 * 1:1 照车机匣 base.apk 的 `com.example.cartools.automation.NeteasePlayback`：
 * BrowserPlayback("com.netease.cloudmusic.iot", "com.netease.cloudmusic.service.AutomotiveService", "NeteasePlayback")
 */
object NeteasePlayback {
    const val PACKAGE = "com.netease.cloudmusic.iot"
    private const val SERVICE = "com.netease.cloudmusic.service.AutomotiveService"
    private val probe = BrowserPlayback(PACKAGE, SERVICE, "NeteasePlayback")

    fun ensure(context: Context) = probe.ensure(context)
    fun isConnected(): Boolean = probe.isConnected()
    fun isPlaying(): Boolean = probe.isPlaying()
    fun stop() = probe.stop()
}

/**
 * 1:1 照车机匣 base.apk 的 `com.example.cartools.automation.AuxioPlayback`：
 * BrowserPlayback("org.oxycblt.auxio.debug", "org.oxycblt.auxio.AuxioService", "AuxioPlayback")
 * 兜底广播的接收器组件 = org.oxycblt.auxio.playback.service.MediaButtonReceiver
 */
object AuxioPlayback {
    const val PACKAGE = "org.oxycblt.auxio.debug"
    private const val SERVICE = "org.oxycblt.auxio.AuxioService"
    const val MEDIA_BUTTON_RECEIVER = "org.oxycblt.auxio.playback.service.MediaButtonReceiver"
    private val probe = BrowserPlayback(PACKAGE, SERVICE, "AuxioPlayback")

    fun ensure(context: Context) = probe.ensure(context)
    fun isControllable(): Boolean = probe.isControllable()
    fun isPlaying(): Boolean = probe.isPlaying()
    fun skip(type: Int): Boolean = probe.skip(type)
    fun stop() = probe.stop()
}