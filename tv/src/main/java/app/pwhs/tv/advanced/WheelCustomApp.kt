package app.pwhs.tv.advanced

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log

/**
 * 方向盘自定义键 189 映射：打开用户选定的第三方 App。
 * 列表只展示用户自己安装的桌面应用（排除系统预装和本 App）。
 */
object WheelCustomApp {

    private const val TAG = "CarTools"
    private const val KEY_DEBOUNCE_MS = 800L
    private val lock = Any()
    private var lastTriggerAt = 0L

    data class AppEntry(val packageName: String, val label: String)

    fun listUserApps(context: Context): List<AppEntry> = runCatching {
        val app = context.applicationContext
        val pm = app.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val ai = ri.activityInfo?.applicationInfo ?: return@mapNotNull null
                val pkg = ai.packageName ?: return@mapNotNull null
                if (pkg == app.packageName) return@mapNotNull null
                // 用户级应用：排除系统预装
                if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) return@mapNotNull null
                val label = runCatching { ri.loadLabel(pm).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: pkg
                AppEntry(pkg, label)
            }
            .distinctBy { it.packageName }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
    }.onFailure {
        Log.w(TAG, "读取用户应用列表失败：${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(emptyList())

    fun labelForPackage(context: Context, packageName: String): String {
        if (packageName.isBlank()) return ""
        return runCatching {
            val pm = context.applicationContext.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrNull().orEmpty().ifBlank { packageName }
    }

    fun selectedPackage(context: Context): String {
        val direct = AdvancedPrefs.customAppPackage(context).trim()
        if (direct.isNotBlank()) return direct
        val target = AdvancedPrefs.customTarget(context).trim()
        return when {
            target.startsWith("pkg:") -> target.removePrefix("pkg:").trim()
            target.contains('.') && target != "seat_heat" && target != "rotate" -> target
            else -> ""
        }
    }

    fun selectedLabel(context: Context): String {
        val saved = AdvancedPrefs.customAppLabel(context).trim()
        if (saved.isNotBlank()) return saved
        return labelForPackage(context, selectedPackage(context))
    }

    fun launchPackage(context: Context, packageName: String): Boolean = runCatching {
        val app = context.applicationContext
        val launch = app.packageManager.getLaunchIntentForPackage(packageName)
            ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        app.startActivity(launch)
        true
    }.onFailure {
        Log.w(TAG, "打开应用 $packageName 失败：${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(false)

    /** 188 微信键：本地直接打开微信（不再走 webapi / root input keyevent）。 */
    fun triggerWeChatKey(context: Context, source: String): String {
        val app = context.applicationContext
        val pm = app.packageManager
        val pkg = "com.tencent.mm"
        val disabled = runCatching {
            when (pm.getApplicationEnabledSetting(pkg)) {
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
                -> true
                else -> !pm.getApplicationInfo(pkg, 0).enabled
            }
        }.getOrDefault(false)
        if (disabled) {
            val msg = "188 微信键：微信已被禁用"
            Log.i(TAG, "$msg source=$source")
            return msg
        }
        val ok = launchPackage(app, pkg)
        val msg = if (ok) "188 打开 微信（$pkg）" else "188 微信键：未安装微信"
        Log.i(TAG, "$msg source=$source")
        return msg
    }

    /** 03 自启动：按已保存的多行自启动项，开机时打开所有开关为开的选定应用。 */
    fun triggerAutoStart(context: Context, source: String): String {
        val app = context.applicationContext
        val rules = AdvancedPrefs.autoStartRules(app).filter { it.enabled && it.packageName.isNotBlank() }
        if (rules.isEmpty()) {
            Log.i(TAG, "自启动未配置启用项 source=$source")
            return "自启动未配置启用项"
        }
        val opened = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (rule in rules) {
            val label = rule.label.ifBlank { labelForPackage(app, rule.packageName) }
            if (launchPackage(app, rule.packageName)) {
                opened += "$label（${rule.packageName}）"
            } else {
                failed += "$label（${rule.packageName}）"
            }
        }
        val msg = buildString {
            append("自启动打开 ${opened.size}/${rules.size} 个应用")
            if (opened.isNotEmpty()) append("：${opened.joinToString("、")}")
            if (failed.isNotEmpty()) append("；失败：${failed.joinToString("、")}")
        }
        Log.i(TAG, "$msg source=$source")
        return msg
    }

    /** 方向盘 189 键触发：按已保存映射打开选定的用户 App（带 800ms 去抖）。 */
    fun triggerCustomKey(context: Context, source: String): String {
        val app = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (now - lastTriggerAt < KEY_DEBOUNCE_MS) return "189 按键已忽略（去抖）"
            lastTriggerAt = now
        }
        if (!AdvancedPrefs.customForwardEnabled(app)) {
            Log.i(TAG, "189 自定义键未开启转发，忽略 source=$source")
            return "189 未开启转发"
        }
        val pkg = selectedPackage(app)
        if (pkg.isBlank()) {
            Log.i(TAG, "189 自定义键未选择应用 source=$source")
            return "189 未选择应用"
        }
        val label = labelForPackage(app, pkg)
        val ok = launchPackage(app, pkg)
        val msg = if (ok) "189 打开 $label（$pkg）" else "189 打开失败：$label（$pkg）"
        Log.i(TAG, "$msg source=$source")
        return msg
    }
}