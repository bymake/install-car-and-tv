package app.pwhs.tv.advanced

import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class AdvancedApi(val baseUrl: String, private val token: String? = null) {

    class ApiException(message: String) : IOException(message)

    private fun buildUrl(path: String): URL {
        val base = baseUrl.trim().trimEnd('/')
        return URL(base + path)
    }

    fun request(method: String, path: String, body: JSONObject? = null, auth: Boolean = true): JSONObject {
        val conn = buildUrl(path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 6000
            conn.readTimeout = 12000
            conn.setRequestProperty("Accept", "application/json")
            if (auth && !token.isNullOrBlank()) {
                // 必须在写 body（会触发连接）之前设置请求头，否则 HttpURLConnection 会抛
                // "Cannot set request property after connection is made"
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (code !in 200..299) {
                val msg = json?.optString("error").orEmpty().ifBlank { "HTTP $code" }
                throw ApiException(msg)
            }
            if (json == null) throw ApiException("服务器返回的不是 JSON")
            if (json.has("ok") && !json.optBoolean("ok", true)) {
                throw ApiException(json.optString("error", "请求失败"))
            }
            return json
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw IOException("无法连接 API：${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    fun get(path: String, auth: Boolean = true) = request("GET", path, auth = auth)
    fun post(path: String, body: JSONObject = JSONObject(), auth: Boolean = true) =
        request("POST", path, body, auth)

    fun put(path: String, body: JSONObject) = request("PUT", path, body)

    fun me(): JSONObject = get("/api/me")
    fun authPolicy(): JSONObject = get("/api/auth/policy", auth = false)
    fun deviceStatus(): JSONObject = get("/api/device/status")
    fun reportDeviceStatus(body: JSONObject): JSONObject = post("/api/device/status", body)

    fun login(username: String, password: String): JSONObject =
        post(
            "/api/login",
            JSONObject().put("username", username).put("password", password),
            auth = false,
        )

    fun wheelMedia(direction: String): JSONObject =
        post("/api/wheel/media", JSONObject().put("direction", direction))

    fun wheelShortcut(key: Int): JSONObject =
        post("/api/wheel/shortcut", JSONObject().put("key", key))

    fun putWheelConfig(body: JSONObject): JSONObject = put("/api/wheel/config", body)

    fun putCabinConfig(body: JSONObject): JSONObject = put("/api/cabin/config", body)

    fun putSeatHeatConfig(body: JSONObject): JSONObject = put("/api/seat-heat/config", body)

    fun seatHeatLink(): JSONObject = get("/api/seat-heat/link")

    fun putSeatHeatLink(enabled: Boolean, threshold: Float): JSONObject =
        put("/api/seat-heat/link", JSONObject().put("enabled", enabled).put("threshold_c", threshold.toDouble()))

    fun reportOutsideTemperature(temp: Float): JSONObject =
        post("/api/car/outside-temperature", JSONObject().put("outsideTemperature", temp.toDouble()))

    fun seatHeatCycle(force: Boolean = false): JSONObject =
        post("/api/seat-heat/cycle", JSONObject().put("force", force))

    companion object {
        fun versionPath(packageName: String, versionCode: Long): String {
            val pkg = URLEncoder.encode(packageName, "UTF-8")
            return "/api/app/version?package=$pkg&versionCode=$versionCode"
        }
    }
}