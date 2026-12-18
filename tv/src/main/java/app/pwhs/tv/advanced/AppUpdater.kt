package app.pwhs.tv.advanced

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 版本检查 + 下载更新包 + 拉起系统安装。 */
object AppUpdater {
    data class VersionInfo(
        val versionName: String,
        val versionCode: Long,
        val downloadUrl: String,
        val changelog: String,
        val packageName: String,
    )

    fun checkVersion(baseUrl: String, packageName: String, versionCode: Long): VersionInfo {
        val json = AdvancedApi(baseUrl, null).get(
            AdvancedApi.versionPath(packageName, versionCode),
            auth = false,
        )
        return parse(json)
    }

    fun parse(json: JSONObject): VersionInfo = VersionInfo(
        versionName = json.optString("versionName"),
        versionCode = json.optLong("versionCode"),
        downloadUrl = json.optString("downloadUrl"),
        changelog = json.optString("changelog"),
        packageName = json.optString("packageName"),
    )

    fun isNewer(info: VersionInfo, currentVersionCode: Long): Boolean =
        info.versionCode > currentVersionCode && info.downloadUrl.isNotBlank()

    fun downloadApk(context: Context, url: String, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        val target = File(dir, "update.apk")
        val tmp = File(dir, "update.apk.part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 20000
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("下载失败：HTTP $code")
            val total = conn.contentLengthLong
            tmp.outputStream().use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var readTotal = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        if (total > 0) {
                            onProgress(((readTotal * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            onProgress(100)
            return target
        } finally {
            conn.disconnect()
        }
    }

    /** 调起系统安装器；未授权“安装未知应用”时先跳到授权页。 */
    fun installApk(context: Context, apk: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updatefile", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
        return true
    }
}