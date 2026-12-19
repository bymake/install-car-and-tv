package app.pwhs.tv.advanced

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 车机方向盘媒体键接收器。
 *
 * 车机（Visteon VehicleService 侧）在按方向盘键时发的广播族：
 *  1. act=com.ts.cockpit.carplay.action.media       extra carplay_media_type=3(下一首)/4(上一首)
 *  2. act=com.ts.cockpit.carplay.action.media.fast  长按快进/快退
 *  3. act=com.ts.cockpit.carplay.action.sirikey     extra carplay_sirikey_type（语音键/自定义键，待现场标定）
 *
 * 1 交给 MediaKeyDispatcher 按现场通道顺序派发给真正在放的播放器（汽水音乐 / 网易云 IoT 等）；
 * 2、3 目前只记录到日志与本机状态（自定义触发的动作要先拿到现场键值再接线）。
 *
 * 开关：高级页「接管媒体键」（AdvancedPrefs.mediaTakeover），默认开启。
 */
class WheelMediaReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return

        when (action) {
            MediaKeyDispatcher.ACTION_CARPLAY_MEDIA -> handleMedia(context, intent)
            MediaKeyDispatcher.ACTION_CARPLAY_MEDIA_FAST -> {
                Log.i("CarTools", "收到长按媒体键广播（fast）extras=${intent.extras}")
                AdvancedPrefs.saveSyncStatus(context, "长按媒体键（fast）")
            }
            MediaKeyDispatcher.ACTION_CARPLAY_SIRIKEY -> {
                val type = intent.getIntExtra(MediaKeyDispatcher.EXTRA_CARPLAY_SIRIKEY_TYPE, -1)
                Log.i(
                    "CarTools",
                    "收到 sirikey 广播：carplay_sirikey_type=$type extras=${intent.extras}",
                )
                AdvancedPrefs.saveSyncStatus(context, "自定义键 sirikey type=$type")
                // 车机把自定义键以广播形式发过来时也按 189 映射处理（type 189 = 自定义键）
                if (type == 189) {
                    val msg = WheelCustomApp.triggerCustomKey(context, "sirikey-broadcast")
                    Log.i("CarTools", msg)
                    AdvancedPrefs.saveSyncStatus(context, msg)
                }
            }
            else -> return
        }
    }

    private fun handleMedia(context: Context, intent: Intent) {
        val mediaType = intent.getIntExtra(MediaKeyDispatcher.EXTRA_CARPLAY_MEDIA_TYPE, -1)
        val direction = MediaKeyDispatcher.directionFor(mediaType) ?: run {
            Log.d("CarTools", "忽略未知 carplay_media_type=$mediaType")
            return
        }
        val hiCarKeyCode = when (direction) {
            "next" -> android.view.KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> -1
        }
        val pending = goAsync()
        try {
            // HiCar 开着且 OpenHC 已和手机协商好按键：合成 KeyEvent 转给 HiCar 手机；否则走本地媒体切换
            HiCarBridge.forwardMediaKeyAsync(context, hiCarKeyCode) { handledByHiCar ->
                if (handledByHiCar) {
                    Log.i("CarTools", "方向盘媒体键 $direction -> HiCar")
                    AdvancedPrefs.saveSyncStatus(context, "方向盘媒体键 $direction · HiCar")
                    pending.finish()
                    return@forwardMediaKeyAsync
                }
                if (!isEnabled(context)) {
                    Log.d("CarTools", "媒体键接管已关闭，忽略 direction=$direction")
                    pending.finish()
                    return@forwardMediaKeyAsync
                }
                try {
                    MediaKeyDispatcher.dispatchAsync(context, direction) { channel ->
                        Log.i("CarTools", "方向盘媒体键 $direction -> $channel")
                        AdvancedPrefs.saveSyncStatus(context, "方向盘媒体键 $direction · $channel")
                        pending.finish()
                    }
                } catch (e: Exception) {
                    Log.w("CarTools", "方向盘媒体键 $direction 处理失败：${e.message}")
                    pending.finish()
                }
            }
        } catch (e: Exception) {
            Log.w("CarTools", "方向盘媒体键 $direction 处理失败：${e.message}")
            pending.finish()
        }
    }

    private fun isEnabled(context: Context): Boolean = runCatching {
        // 与高级页「接管媒体键」开关同一份配置（默认开启）
        AdvancedPrefs.mediaTakeover(context)
    }.getOrDefault(true)
}
