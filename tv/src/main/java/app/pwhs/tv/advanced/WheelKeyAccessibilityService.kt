package app.pwhs.tv.advanced

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * 方向盘媒体键的无障碍按键抓取通道（照车机匣 base.apk 的做法）。
 *
 * 为什么需要它：
 *   车机（Visteon / 腾讯车联）把方向盘上的上/下一曲按键只派给它自己那套应用，
 *   第三方播放器（汽水音乐 com.luna.music）拿不到 KeyEvent，所以按了没反应；
 *   车机广播 com.ts.cockpit.carplay.action.media 只在 CarPlay 场景才发，
 *   普通蓝牙/本地音乐下根本不发。base.apk 就是用 AccessibilityService
 *   的 canRequestFilterKeyEvents 在系统层把按键拦下来，再自己派发给真正在放的播放器。
 *
 * 现场约束：
 *   - 只读按键、只派发媒体控制命令，不注入系统输入、不改车机任何配置；
 *   - 需要用户在「设置 → 无障碍」里手动开启一次（无 root 无法自动授予）。
 *
 * 自学习：所有按键都打日志 `按键事件 code=xx action=..`，方便现场标定车机实际键值。
 */
class WheelKeyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        // 这段一旦抛异常，系统会认为服务绑定失败并把无障碍开关弹回去（现场"开了保存不了"），
        // 所以整段包住，绝不让它冒泡。
        runCatching {
            // 1:1 照 base.apk InputWatchService.onServiceConnected：
            // flags 清 FLAG_REQUEST_TOUCH_EXPLORATION_MODE(4)，再置 0x20(按键过滤) | 0x40(a11y 按钮)；
            // eventTypes 置 0x20(窗口状态) | 0x400000(窗口变化) | 0x800(窗口内容变化)
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.flags = (info.flags and 4.inv()) or 0x20 or 0x40
            info.eventTypes = info.eventTypes or 0x20 or 0x400000 or 0x800
            info.notificationTimeout = 50
            serviceInfo = info
        }.onFailure { Log.w(TAG, "设置 serviceInfo 失败：${it.javaClass.simpleName}: ${it.message}") }
        Log.i(TAG, "无障碍按键通道已连接，等待方向盘按键")
        instance = this
        runCatching { AdvancedPrefs.saveSyncStatus(this, "方向盘按键通道就绪（无障碍）") }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        val type = event.eventType
        // 1:1 照 base.apk InputWatchService.onAccessibilityEvent：
        //   TYPE_WINDOW_STATE_CHANGED → VisiblePackages.noteTop(pkg) + syncReverse()
        //   TYPE_WINDOWS_CHANGED(0x400000) → syncReverse()
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            VisiblePackages.noteTop(pkg)
            VisiblePackages.notePlayer(pkg)
            syncVisibleWindows()
        } else if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            syncVisibleWindows()
        }
        // 现场排查用的前台包名日志（与 VisiblePackages 同源）
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !pkg.isNullOrEmpty() && pkg != lastTopPackage) {
            Log.i(TAG, "前台窗口变为 $pkg")
            lastTopPackage = pkg
        }
    }

    /**
     * 1:1 照 base.apk InputWatchService.syncReverse：遍历 AccessibilityService.windows，
     * 取 displayId==0 的窗口根节点包名 → VisiblePackages.update(list) → noteTop(...)。
     *
     * 现场修正：旧实现 noteTop 取的是列表第一个（常常是 com.android.systemui 状态栏窗口），
     * 导致"前台是谁"判断失真。这里改为优先取系统标记 isActive 的应用窗口包名，
     * 取不到才退回列表第一个；同时记住真正的前台播放器（供高级页按钮兜底用）。
     */
    private fun syncVisibleWindows() {
        val wins = windows.orEmpty()
        fun displayOk(w: android.view.accessibility.AccessibilityWindowInfo): Boolean =
            if (android.os.Build.VERSION.SDK_INT >= 30) w.displayId == 0 else true
        val packages = wins.mapNotNull { w ->
            if (!displayOk(w)) null else runCatching { w.root?.packageName?.toString() }.getOrNull()
        }
        VisiblePackages.update(packages)
        val active = wins.firstOrNull { w ->
            displayOk(w) &&
                w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                w.isActive
        }?.let { w -> runCatching { w.root?.packageName?.toString() }.getOrNull() }
        if (!active.isNullOrBlank()) {
            VisiblePackages.noteTop(active)
            VisiblePackages.notePlayer(active)
        }
        // active 取不到时保留上一次的 top（旧写法退回列表第一个，常常是 systemui 状态栏，
        // 会把"前台是谁"冲成 systemui，切前台瞬间尤其明显）
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean = try {
        handleKey(event)
    } catch (t: Throwable) {
        Log.w(TAG, "按键处理异常：${t.javaClass.simpleName}: ${t.message}")
        false
    }

    private fun handleKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        // 现场标定用：先全量记录，再决定要不要拦
        Log.i(TAG, "按键事件 code=$code action=${event.action} repeat=${event.repeatCount} " +
            "name=${KeyEvent.keyCodeToString(code)}")

        // 方向盘自定义键 189（KEYCODE_VIDEO_APP_2）：拦截并打开 189 映射里选定的用户 App。
        // 触发时机照 base.apk InputWatchService：ACTION_UP 时执行，按下/抬起都消费掉。
        if (code == KEY_CUSTOM_189) {
            if (event.action == KeyEvent.ACTION_UP) {
                val msg = WheelCustomApp.triggerCustomKey(this, "a11y-key189")
                Log.i(TAG, msg)
                AdvancedPrefs.saveSyncStatus(this, msg)
            }
            return true
        }

        if (event.action != KeyEvent.ACTION_DOWN) {
            // HiCar 开着时，先让 OpenHC 处理抬起（它的按下是转给 HiCar 手机的那次）；没转过就照旧不消费
            if (HiCarBridge.isEnabled(this) && HiCarBridge.isMediaKeyCode(code) &&
                HiCarBridge.onKeyEvent(event)
            ) {
                Log.i(TAG, "HiCar 接管方向盘媒体键抬起 code=$code")
                return true
            }
            return false
        }

        // HiCar 开着：车机媒体键先交给内置 OpenHC 转给 HiCar 手机；未连接/不吃这个键则回落本地媒体切换
        if (HiCarBridge.isEnabled(this) && HiCarBridge.isMediaKeyCode(code) && HiCarBridge.onKeyEvent(event)) {
            Log.i(TAG, "HiCar 接管方向盘媒体键 code=$code")
            AdvancedPrefs.saveSyncStatus(this, "HiCar 方向盘媒体键 code=$code")
            return true
        }

        if (!AdvancedPrefs.mediaTakeover(this)) return false

        val direction = when (code) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> DIRECTION_NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> DIRECTION_PREVIOUS
            // 部分车机把上/下一曲映射成快进快退
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> DIRECTION_NEXT
            KeyEvent.KEYCODE_MEDIA_REWIND -> DIRECTION_PREVIOUS
            else -> return false
        }

        Log.i(TAG, "无障碍拦到方向盘媒体键 code=$code -> $direction")
        MediaKeyDispatcher.dispatchAsync(this, direction) { channel ->
            Log.i(TAG, "方向盘媒体键(无障碍) $direction -> $channel")
            AdvancedPrefs.saveSyncStatus(this, "方向盘媒体键 $direction · $channel")
        }
        // 消费掉，避免车机自带的那套再处理一次导致双跳
        return true
    }

    override fun onDestroy() {
        Log.i(TAG, "无障碍按键通道已断开")
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CarTools"
        private const val KEY_CUSTOM_189 = 189
        private const val DIRECTION_NEXT = "next"
        private const val DIRECTION_PREVIOUS = "previous"

        /** 车机现场：汽水音乐（com.luna.music）竖屏信息流，切歌靠上/下滑，不吃媒体键。 */
        const val PKG_LUNA = "com.luna.music"

        @Volatile
        private var instance: WheelKeyAccessibilityService? = null

        @Volatile
        var lastTopPackage: String = ""
            private set

        /** 开关重开 / 派发前强制刷新一次"当前可见窗口 + 前台包名"（无障碍没绑定时静默跳过）。 */
        fun requestResync(): Boolean {
            val service = instance ?: return false
            return runCatching { service.syncVisibleWindows(); true }.getOrDefault(false)
        }

        /**
         * 竖滑切歌（1:1 照 base.apk `InputWatchService$Companion.swipeVertical`）：
         * midX = 宽 * 0.5，top = 高 * 0.28，bottom = 高 * 0.72，时长 280ms；
         * next=true 从 bottom 划到 top（上滑），false 反向（下滑）。
         */
        fun swipeVertical(next: Boolean): Boolean {
            val service = instance ?: return false
            val m = service.resources.displayMetrics
            val midX = m.widthPixels * 0.5f
            val top = m.heightPixels * 0.28f
            val bottom = m.heightPixels * 0.72f
            val path = android.graphics.Path()
            if (next) {
                path.moveTo(midX, bottom)
                path.lineTo(midX, top)
            } else {
                path.moveTo(midX, top)
                path.lineTo(midX, bottom)
            }
            val stroke = android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, 280L)
            val gesture = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(stroke)
                .build()
            return service.dispatchGesture(gesture, null, null)
        }

        /**
         * 本 APK 的按键通道是否已在系统里启用。
         *
         * 以 AccessibilityManager 的启用列表为准（官方口径，普通应用可读）；
         * Settings.Secure 只作为兜底，部分车机 ROM 对三方应用读 secure 设置返回空，
         * 只信 secure 会误判成"没开成功"。
         */
        fun isEnabled(ctx: Context): Boolean {
            val target = android.content.ComponentName(ctx, WheelKeyAccessibilityService::class.java)
            runCatching {
                val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                val list = am?.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
                ).orEmpty()
                for (info in list) {
                    val si = info.resolveInfo?.serviceInfo ?: continue
                    if (si.packageName == target.packageName && si.name == target.className) return true
                }
            }
            return runCatching {
                Settings.Secure.getString(
                    ctx.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                ).orEmpty().contains("${ctx.packageName}/")
            }.getOrDefault(false)
        }

        /**
         * 尝试自动把本应用无障碍服务补进系统启用列表（需要 WRITE_SECURE_SETTINGS 权限，
         * 调试版可用 `adb shell pm grant app.pwhs.universalinstaller android.permission.WRITE_SECURE_SETTINGS`
         * 授权一次）。车机重启后系统可能清掉第三方无障碍开关，靠它自动恢复。
         */
        fun ensureEnabled(ctx: Context): Boolean {
            if (isEnabled(ctx)) return true
            val app = ctx.applicationContext
            val comp = android.content.ComponentName(app, WheelKeyAccessibilityService::class.java)
            val flat = comp.flattenToString()
            val resolver = app.contentResolver
            val cur = runCatching {
                Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull().orEmpty()
            val parts = cur.split(':')
                .filter { it.isNotBlank() && it != flat && it != "${app.packageName}/${WheelKeyAccessibilityService::class.java.name}" }
                .toMutableList()
            parts.add(flat)
            val okString = runCatching {
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    parts.joinToString(":"),
                )
            }.getOrDefault(false)
            val okInt = runCatching {
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }.getOrDefault(false)
            Log.i(TAG, "自动补齐无障碍按键通道：putString=$okString putInt=$okInt")
            return okString || okInt
        }

        /** 现场诊断：把系统无障碍的真实状态拼成一行文本，便于截图定位"开了保存不了"。 */
        fun diagnose(ctx: Context): String {
            val enabledSetting = runCatching {
                Settings.Secure.getString(
                    ctx.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull()
            val onOff = runCatching {
                Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED)
            }.getOrNull()
            val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            val ours = isEnabled(ctx)
            val names = runCatching {
                am?.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
                ).orEmpty().mapNotNull { it.resolveInfo?.serviceInfo?.packageName }.distinct()
            }.getOrDefault(emptyList())
            return "无障碍总开关=$onOff · 我方=${if (ours) "已启用" else "未启用"} · " +
                "系统已启用=[${names.joinToString(",")}] · secure=${enabledSetting ?: "读取失败"}"
        }

        /** 跳到本服务的无障碍详情页（有些车机只认详情页，列表页切不动）。 */
        fun openDetailSettings(ctx: Context): Boolean {
            val comp = android.content.ComponentName(ctx, WheelKeyAccessibilityService::class.java)
            val ok = runCatching {
                ctx.startActivity(
                    Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                        .setData(android.net.Uri.parse("package:${ctx.packageName}"))
                        .putExtra("android.intent.extra.COMPONENT_NAME", comp.flattenToString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            }.getOrDefault(false)
            if (!ok) openSettings(ctx)
            return ok
        }

        /** 跳到系统无障碍设置页，让用户手动打开本服务。 */
        fun openSettings(ctx: Context) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { Log.w(TAG, "打开无障碍设置失败：${it.message}") }
        }
    }
}
