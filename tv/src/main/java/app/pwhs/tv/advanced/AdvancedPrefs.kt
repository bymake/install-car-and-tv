package app.pwhs.tv.advanced

import android.content.Context

/**
 * 第 1 层持久化：高级页的全部配置（API 地址、登录态、各功能开关/目标/档位）都落盘到
 * SharedPreferences `advanced_panel`，重启车机、杀进程后不丢；后台服务读的也是这一份。
 */
object AdvancedPrefs {
    private const val FILE = "advanced_panel"
    const val DEFAULT_BASE_URL = "http://192.168.10.88:8090"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---- 连接与登录 ----
    fun baseUrl(ctx: Context): String =
        sp(ctx).getString("api_base", DEFAULT_BASE_URL).orEmpty().ifBlank { DEFAULT_BASE_URL }

    fun setBaseUrl(ctx: Context, value: String) {
        sp(ctx).edit().putString("api_base", value.trim().trimEnd('/')).apply()
    }

    fun username(ctx: Context): String = sp(ctx).getString("username", "").orEmpty()
    fun token(ctx: Context): String = sp(ctx).getString("token", "").orEmpty()
    fun tokenExpiresAt(ctx: Context): Long = sp(ctx).getLong("token_expires_at", 0L)

    fun saveSession(ctx: Context, username: String, token: String, expiresInSeconds: Long) {
        val expiresAt = System.currentTimeMillis() + expiresInSeconds * 1000L
        sp(ctx).edit()
            .putString("username", username)
            .putString("token", token)
            .putLong("token_expires_at", expiresAt)
            .commit()
    }

    fun clearSession(ctx: Context) {
        sp(ctx).edit().remove("username").remove("token").remove("token_expires_at").commit()
    }

    fun isLoggedIn(ctx: Context): Boolean {
        val token = token(ctx)
        val expires = tokenExpiresAt(ctx)
        return token.isNotBlank() && (expires == 0L || expires > System.currentTimeMillis())
    }

    // ---- 云端登录开关策略缓存 ----
    /** 返回 null 表示尚未从服务端获取过策略。 */
    fun cachedLoginRequired(ctx: Context): Boolean? =
        if (sp(ctx).contains("login_required")) sp(ctx).getBoolean("login_required", true) else null

    fun saveLoginRequired(ctx: Context, required: Boolean) {
        sp(ctx).edit().putBoolean("login_required", required).apply()
    }

    // ---- 第 2 层后台保活 ----
    fun backgroundEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("background_enabled", false)

    fun setBackgroundEnabled(ctx: Context, enabled: Boolean) {
        sp(ctx).edit().putBoolean("background_enabled", enabled).commit()
    }

    /** 至少打开一个后台功能才拉起前台服务（对应 anyEnabled()）。 */
    fun anyEnabled(ctx: Context): Boolean = backgroundEnabled(ctx)

    /**
     * 服务是否需要常驻。
     *
     * 方向盘媒体键接管（默认开启）依赖进程内动态注册的接收器：
     * 车机发的是隐式广播，清单里的静态接收器会被系统判为 Skipped，
     * 只有进程活着才收得到。所以「接管媒体键」本身也必须把服务顶起来，
     * 否则车机重启后没人注册接收器，方向盘按键就彻底失效。
     */
    fun keepAliveNeeded(ctx: Context): Boolean = backgroundEnabled(ctx) || mediaTakeover(ctx)

    // ---- 功能 6：方向盘 ----
    fun mediaTakeover(ctx: Context): Boolean = sp(ctx).getBoolean("media_takeover", true)
    fun forwardEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("forward_enabled", false)
    fun wechatForwardEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("wechat_forward_enabled", false)
    fun wechatTarget(ctx: Context): String = sp(ctx).getString("wechat_target", "wechat").orEmpty()
    fun customForwardEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("custom_forward_enabled", false)
    fun customTarget(ctx: Context): String = sp(ctx).getString("custom_target", "seat_heat").orEmpty()

    fun saveWheel(
        ctx: Context,
        mediaTakeover: Boolean,
        forwardEnabled: Boolean,
        wechatForwardEnabled: Boolean,
        wechatTarget: String,
        customForwardEnabled: Boolean,
        customTarget: String,
    ) {
        sp(ctx).edit()
            .putBoolean("media_takeover", mediaTakeover)
            .putBoolean("forward_enabled", forwardEnabled)
            .putBoolean("wechat_forward_enabled", wechatForwardEnabled)
            .putString("wechat_target", wechatTarget)
            .putBoolean("custom_forward_enabled", customForwardEnabled)
            .putString("custom_target", customTarget)
            .commit()
    }

    // ---- 功能 7：座舱联动 ----
    fun cabinOpenWindowCloseAc(ctx: Context): Boolean = sp(ctx).getBoolean("cabin_open_window_close_ac", true)
    fun cabinCloseWindowOpenAc(ctx: Context): Boolean = sp(ctx).getBoolean("cabin_close_window_open_ac", true)
    fun cabinOpenAcCloseWindows(ctx: Context): Boolean = sp(ctx).getBoolean("cabin_open_ac_close_windows", true)
    fun cabinHoldSeconds(ctx: Context): Int = sp(ctx).getInt("cabin_hold_seconds", 30)

    fun saveCabin(
        ctx: Context,
        openWindowCloseAc: Boolean,
        closeWindowOpenAc: Boolean,
        openAcCloseWindows: Boolean,
        holdSeconds: Int,
    ) {
        sp(ctx).edit()
            .putBoolean("cabin_open_window_close_ac", openWindowCloseAc)
            .putBoolean("cabin_close_window_open_ac", closeWindowOpenAc)
            .putBoolean("cabin_open_ac_close_windows", openAcCloseWindows)
            .putInt("cabin_hold_seconds", holdSeconds)
            .commit()
    }

    // ---- 功能 9：座椅加热联动 ----
    fun engineHeatEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("engine_heat_seat_enabled", false)
    fun engineHeatLevel(ctx: Context): Int = sp(ctx).getInt("engine_heat_seat_level", 1)
    fun tempLinkEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("temp_link_enabled", true)
    fun tempThreshold(ctx: Context): Float = sp(ctx).getFloat("temp_threshold_c", 10f)
    fun lastOutsideTemp(ctx: Context): Float? =
        if (sp(ctx).contains("last_outside_temp")) sp(ctx).getFloat("last_outside_temp", 0f) else null

    fun saveSeat(
        ctx: Context,
        engineHeatEnabled: Boolean,
        engineHeatLevel: Int,
        tempLinkEnabled: Boolean,
        tempThreshold: Float,
    ) {
        sp(ctx).edit()
            .putBoolean("engine_heat_seat_enabled", engineHeatEnabled)
            .putInt("engine_heat_seat_level", engineHeatLevel)
            .putBoolean("temp_link_enabled", tempLinkEnabled)
            .putFloat("temp_threshold_c", tempThreshold)
            .commit()
    }

    fun saveOutsideTemp(ctx: Context, temp: Float) {
        sp(ctx).edit().putFloat("last_outside_temp", temp).commit()
    }

    /**
     * 座椅加热联动「变量等式」规则：
     *   室外温度 < temp（°C）且开关开启 → 车机通电后开启座椅加热 level 挡。
     * 目前只做本地存储与前端编辑，车机侧执行（读温度/VHAL 下发挡位）后续接。
     */
    class SeatHeatRule(val temp: String = "", val level: Int = 1, val enabled: Boolean = true)

    fun seatHeatRules(ctx: Context): List<SeatHeatRule> {
        val raw = sp(ctx).getString("seat_heat_rules", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.optJSONObject(i) ?: return@map SeatHeatRule()
                SeatHeatRule(
                    temp = o.optString("temp", ""),
                    level = o.optInt("level", 1).coerceIn(1, 3),
                    enabled = o.optBoolean("enabled", true),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveSeatHeatRules(ctx: Context, rules: List<SeatHeatRule>) {
        val arr = org.json.JSONArray()
        rules.forEach { r ->
            arr.put(
                org.json.JSONObject()
                    .put("temp", r.temp)
                    .put("level", r.level)
                    .put("enabled", r.enabled),
            )
        }
        sp(ctx).edit().putString("seat_heat_rules", arr.toString()).commit()
    }

    // ---- 后台服务状态 ----
    fun lastSyncAt(ctx: Context): Long = sp(ctx).getLong("last_sync_at", 0L)
    fun lastSyncStatus(ctx: Context): String = sp(ctx).getString("last_sync_status", "").orEmpty()

    fun saveSyncStatus(ctx: Context, status: String) {
        sp(ctx).edit()
            .putString("last_sync_status", status)
            .putLong("last_sync_at", System.currentTimeMillis())
            .commit()
    }
}