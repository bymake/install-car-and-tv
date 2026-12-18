package app.pwhs.tv.advanced

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 本地执行器：远程 API 只返回“关键参数 action”，由本 APK 内置的 cartools 能力在车机上拼装并执行。
 *
 * 本 APK 就是车机匣的替代品，不依赖外部 com.example.cartools：
 *  - media_key：本地调用 AudioManager 派发媒体按键（上一首/下一首）
 *  - keyevent：本地注入 188 / 189 按键（root，带 800ms 去抖）
 *  - apply_prefs：写入本 App 自己的 SharedPreferences（cartools.xml），无需 root、不碰别的应用
 */
object CarToolsExecutor {

    /** 本 App 内置 cartools 的配置存储（/data/data/app.pwhs.universalinstaller/shared_prefs/cartools.xml）。 */
    const val PREFS_NAME = "cartools"
    private const val KEY_DEBOUNCE_MS = 800L
    private val lastKeyAt = mutableMapOf<Int, Long>()

    private data class ShellResult(val exitCode: Int, val output: String)

    fun execute(context: Context, response: JSONObject) {
        val action = response.optJSONObject("action") ?: return
        when (val type = action.optString("type")) {
            "media_key", "media_broadcast" -> sendMediaKey(context, action.optString("direction"))
            "keyevent" -> sendKeyEvent(action.optInt("key"))
            "apply_prefs" -> {
                val updates = action.optJSONObject("updates") ?: JSONObject()
                applyCartoolsPrefs(context, updates)
            }
            else -> throw IOException("未知的本地动作类型：$type")
        }
    }

    fun deviceStatus(context: Context): JSONObject {
        val accessibility = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull().orEmpty()
        return JSONObject()
            .put("state", "device")
            .put("model", Build.MODEL.orEmpty())
            .put("android", Build.VERSION.RELEASE.orEmpty())
            .put("root", hasRoot())
            // 本 App 内置 cartools，不再依赖外部车机匣应用
            .put("cartools_ready", true)
            .put("accessibility_services", accessibility)
    }

    private fun sendMediaKey(context: Context, direction: String) {
        val keyCode = when (direction) {
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> throw IOException("未知的媒体方向参数：$direction")
        }
        val audio = context.getSystemService(AudioManager::class.java)
            ?: throw IOException("系统音频服务不可用")
        val now = SystemClockProvider.now()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun sendKeyEvent(key: Int) {
        if (key <= 0) throw IOException("非法按键参数：$key")
        val now = SystemClockProvider.now()
        synchronized(lastKeyAt) {
            val last = lastKeyAt[key] ?: 0L
            if (now - last < KEY_DEBOUNCE_MS) {
                throw IOException("按键 $key 触发过于频繁（0.8s 去抖）")
            }
            lastKeyAt[key] = now
        }
        val result = runShell("input keyevent $key", asRoot = true)
        if (result.exitCode != 0) {
            throw IOException("本地注入按键 $key 失败：${result.output.take(200).ifBlank { "exit=${result.exitCode}" }}")
        }
    }

    /** 把云端下发的 prefs 键值写入本 App 自己的 cartools SharedPreferences。 */
    private fun applyCartoolsPrefs(context: Context, updates: JSONObject) {
        if (updates.length() == 0) return
        val editor = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        val keys = updates.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = updates.get(key)) {
                is Boolean -> editor.putBoolean(key, value)
                is Number -> editor.putInt(key, value.toInt())
                else -> editor.putString(key, value.toString())
            }
        }
        if (!editor.commit()) {
            throw IOException("写入本机 cartools 配置失败")
        }
    }

    private fun hasRoot(): Boolean = runCatching {
        val result = runShell("id", asRoot = true, timeoutSeconds = 3L)
        result.exitCode == 0 && result.output.contains("uid=0")
    }.getOrDefault(false)

    private fun runShell(cmd: String, asRoot: Boolean, timeoutSeconds: Long = 12L): ShellResult {
        val process = try {
            val builder = if (asRoot) ProcessBuilder("su", "-c", cmd) else ProcessBuilder("sh", "-c", cmd)
            builder.redirectErrorStream(true).start()
        } catch (e: Exception) {
            throw IOException("无法执行${if (asRoot) " root" else ""}命令：${e.message ?: e.javaClass.simpleName}")
        }
        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            throw IOException("本地命令执行超时：${cmd.take(60)}")
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        return ShellResult(process.exitValue(), output)
    }

    private object SystemClockProvider {
        fun now(): Long = android.os.SystemClock.uptimeMillis()
    }
}