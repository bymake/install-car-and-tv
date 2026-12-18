package app.pwhs.tv.advanced

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Base64
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringWriter
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * 本地执行器：远程 API 只返回“关键参数 action”，由本 APK 在车机上拼装并执行。
 *
 * 支持的动作：
 *  - media_broadcast：发送车机媒体广播（方向盘上一首/下一首）
 *  - keyevent：本地注入 188 / 189 按键（root，带 800ms 去抖）
 *  - apply_prefs：本地 root 写入车机匣 cartools.xml 配置
 */
object CarToolsExecutor {

    const val CARTOOLS_PACKAGE = "com.example.cartools"
    private const val PREFS_PATH = "/data/data/$CARTOOLS_PACKAGE/shared_prefs/cartools.xml"
    private const val PREFS_DIR = "/data/data/$CARTOOLS_PACKAGE/shared_prefs"
    private const val KEY_DEBOUNCE_MS = 800L
    private val lastKeyAt = mutableMapOf<Int, Long>()

    private data class ShellResult(val exitCode: Int, val output: String)

    fun execute(context: Context, response: JSONObject) {
        val action = response.optJSONObject("action") ?: return
        when (val type = action.optString("type")) {
            "media_broadcast" -> sendMediaBroadcast(context, action)
            "keyevent" -> sendKeyEvent(action.optInt("key"))
            "apply_prefs" -> {
                val updates = action.optJSONObject("updates") ?: JSONObject()
                applyCartoolsPrefs(context, updates)
            }
            else -> throw IOException("未知的本地动作类型：$type")
        }
    }

    fun deviceStatus(context: Context): JSONObject {
        val installed = runCatching {
            context.packageManager.getPackageInfo(CARTOOLS_PACKAGE, 0)
        }.isSuccess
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
            .put("cartools_installed", installed)
            .put("accessibility_services", accessibility)
    }

    private fun sendMediaBroadcast(context: Context, action: JSONObject) {
        val intentAction = action.optString("action").ifBlank {
            throw IOException("缺少媒体广播 action")
        }
        val pkg = action.optString("package").ifBlank { CARTOOLS_PACKAGE }
        val mediaType = action.optInt("carplay_media_type", -1)
        if (mediaType < 0) throw IOException("缺少 carplay_media_type 参数")
        val intent = Intent(intentAction)
            .setPackage(pkg)
            .putExtra("carplay_media_type", mediaType)
        context.sendBroadcast(intent)
    }

    private fun sendKeyEvent(key: Int) {
        if (key <= 0) throw IOException("非法按键参数：$key")
        val now = System.currentTimeMillis()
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

    private fun applyCartoolsPrefs(context: Context, updates: JSONObject) {
        if (updates.length() == 0) return
        val installed = runCatching {
            context.packageManager.getPackageInfo(CARTOOLS_PACKAGE, 0)
        }.isSuccess
        if (!installed) {
            throw IOException("本机未安装车机匣（$CARTOOLS_PACKAGE），无法下发配置")
        }

        val read = runShell("cat $PREFS_PATH", asRoot = true)
        val xmlText = if (read.exitCode == 0) read.output.trim() else ""
        val doc = try {
            val factory = DocumentBuilderFactory.newInstance()
            val builder = factory.newDocumentBuilder()
            if (xmlText.isBlank()) {
                builder.newDocument().apply { appendChild(createElement("map")) }
            } else {
                builder.parse(ByteArrayInputStream(xmlText.toByteArray(Charsets.UTF_8)))
            }
        } catch (e: Exception) {
            throw IOException("本机车机匣配置文件解析失败：${e.message ?: e.javaClass.simpleName}")
        }

        val root = doc.documentElement ?: throw IOException("车机匣配置文件缺少根节点")
        val byName = mutableMapOf<String, Element>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element) {
                val name = node.getAttribute("name")
                if (name.isNotBlank()) byName[name] = node
            }
        }

        val keys = updates.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = updates.get(key)
            val (tag, text) = when (value) {
                is Boolean -> "boolean" to value.toString()
                is Number -> "int" to value.toInt().toString()
                else -> "string" to value.toString()
            }
            var node = byName[key]
            if (node == null || node.tagName != tag) {
                val fresh = doc.createElement(tag)
                fresh.setAttribute("name", key)
                if (node != null) {
                    root.replaceChild(fresh, node)
                } else {
                    root.appendChild(fresh)
                }
                node = fresh
                byName[key] = fresh
            }
            node.textContent = text
        }

        val xmlOut = StringWriter().use { writer ->
            val transformer = TransformerFactory.newInstance().newTransformer().apply {
                setOutputProperty(OutputKeys.ENCODING, "utf-8")
                setOutputProperty(OutputKeys.STANDALONE, "yes")
                setOutputProperty(OutputKeys.INDENT, "no")
            }
            transformer.transform(DOMSource(doc), StreamResult(writer))
            writer.toString()
        }

        val uidOut = runShell("stat -c %u /data/data/$CARTOOLS_PACKAGE", asRoot = true)
        val uid = uidOut.output.trim().toIntOrNull() ?: 0
        val b64 = Base64.encodeToString(xmlOut.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val tmp = "$PREFS_DIR/.cartools.xml.tmp"
        val cmd = "mkdir -p '$PREFS_DIR' && " +
            "printf '%s' '$b64' | base64 -d > '$tmp' && " +
            "chown $uid:$uid '$tmp' && chmod 660 '$tmp' && " +
            "mv -f '$tmp' '$PREFS_PATH' && " +
            "(restorecon '$PREFS_PATH' 2>/dev/null || true)"
        val write = runShell(cmd, asRoot = true)
        if (write.exitCode != 0) {
            throw IOException("写入车机匣配置失败：${write.output.take(200).ifBlank { "exit=${write.exitCode}" }}")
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
}