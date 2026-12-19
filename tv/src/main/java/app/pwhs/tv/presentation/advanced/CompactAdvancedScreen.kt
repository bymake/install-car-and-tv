package app.pwhs.tv.presentation.advanced

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.pwhs.tv.advanced.AdvancedApi
import app.pwhs.tv.advanced.AdvancedKeepAliveService
import app.pwhs.tv.advanced.AdvancedPrefs
import app.pwhs.tv.advanced.CarSignals
import app.pwhs.tv.advanced.CarToolsExecutor
import app.pwhs.tv.advanced.MediaKeyDispatcher
import app.pwhs.tv.advanced.WheelKeyAccessibilityService
import app.pwhs.tv.ui.components.AppleButtonSurface
import app.pwhs.tv.ui.components.CompactPageHeader
import app.pwhs.tv.ui.components.TouchSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 竖屏「高级」页：本地 WebAPI 控制面板。
 * - 登录鉴权（token 与 API 地址持久化到 SharedPreferences）
 * - 功能 6/7/9 控制入口，全部走本地 WebAPI
 * - 后台保活开关：前台服务 + 看门狗 + 开机自启
 */
/** 一次刷新里从车机 VHAL 直读到的车况 + 云端联动配置。 */
private data class LocalSignals(
    val link: JSONObject,
    val devName: String,
    val temp: CarSignals.Signal,
    val rpm: CarSignals.Signal,
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CompactAdvancedScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loggedIn by remember { mutableStateOf(AdvancedPrefs.isLoggedIn(context)) }
    // 云端登录开关策略：null=首次正在查询，true=需要登录，false=免登录直接进入功能区
    var loginRequired by remember { mutableStateOf(AdvancedPrefs.cachedLoginRequired(context)) }
    // 策略请求是否已返回；未返回前先不渲染登录页/功能区，避免关开关时闪现登录框
    var policyReady by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(AdvancedPrefs.baseUrl(context)) }
    var username by remember { mutableStateOf(AdvancedPrefs.username(context).ifBlank { "admin" }) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var statusLine by remember { mutableStateOf("") }

    // 功能 6
    var mediaTakeover by remember { mutableStateOf(AdvancedPrefs.mediaTakeover(context)) }
    var keyChannelOn by remember { mutableStateOf(WheelKeyAccessibilityService.isEnabled(context)) }
    var keyDiag by remember { mutableStateOf(WheelKeyAccessibilityService.diagnose(context)) }
    val forwardEnabled by remember { mutableStateOf(AdvancedPrefs.forwardEnabled(context)) }
    var customForwardEnabled by remember { mutableStateOf(AdvancedPrefs.customForwardEnabled(context)) }
    var customTarget by remember { mutableStateOf(AdvancedPrefs.customTarget(context)) }

    // 功能 7
    var openWindowCloseAc by remember { mutableStateOf(AdvancedPrefs.cabinOpenWindowCloseAc(context)) }
    var closeWindowOpenAc by remember { mutableStateOf(AdvancedPrefs.cabinCloseWindowOpenAc(context)) }
    var openAcCloseWindows by remember { mutableStateOf(AdvancedPrefs.cabinOpenAcCloseWindows(context)) }
    var holdSeconds by remember { mutableStateOf(AdvancedPrefs.cabinHoldSeconds(context)) }

    // 功能 9
    var engineHeatEnabled by remember { mutableStateOf(AdvancedPrefs.engineHeatEnabled(context)) }
    var engineHeatLevel by remember { mutableStateOf(AdvancedPrefs.engineHeatLevel(context)) }
    var tempLinkEnabled by remember { mutableStateOf(AdvancedPrefs.tempLinkEnabled(context)) }
    var tempThresholdText by remember { mutableStateOf(AdvancedPrefs.tempThreshold(context).toString()) }
    var tempReportText by remember { mutableStateOf("") }
    var outsideTempText by remember { mutableStateOf("--") }
    var outsideTempSource by remember { mutableStateOf("") }
    var engineRpmText by remember { mutableStateOf("--") }
    var linkReason by remember { mutableStateOf("") }

    // 后台保活
    var backgroundEnabled by remember { mutableStateOf(AdvancedPrefs.backgroundEnabled(context)) }
    var syncStatus by remember { mutableStateOf(AdvancedPrefs.lastSyncStatus(context)) }

    fun api(): AdvancedApi = AdvancedApi(
        AdvancedPrefs.baseUrl(context),
        if (loginRequired == false) "" else AdvancedPrefs.token(context),
    )

    fun isConnectionError(raw: String): Boolean =
        raw.contains("Failed to connect", ignoreCase = true) ||
            raw.contains("timed out", ignoreCase = true) ||
            raw.contains("Unable to resolve", ignoreCase = true) ||
            raw.contains("无法连接")

    fun friendlyError(err: Throwable?): String {
        val raw = err?.message.orEmpty()
        return when {
            raw.contains("用户名或密码") || raw.contains("用户名或密码错误") -> "用户名或密码错误"
            isConnectionError(raw) -> "无法连接 API 服务，请确认电脑端 server.py 正在运行且网络可达"
            else -> raw.ifBlank { err?.javaClass?.simpleName ?: "未知错误" }
        }
    }

    fun persistWheel() {
        AdvancedPrefs.saveWheel(
            context, mediaTakeover, forwardEnabled,
            AdvancedPrefs.wechatForwardEnabled(context), AdvancedPrefs.wechatTarget(context),
            customForwardEnabled, customTarget,
        )
    }

    fun runAction(label: String, block: () -> String) {
        if (busy) return
        scope.launch {
            busy = true
            message = "$label…"
            val result = withContext(Dispatchers.IO) { runCatching { block() } }
            busy = false
            val err = result.exceptionOrNull()
            message = if (err != null) "$label 失败：${friendlyError(err)}" else result.getOrNull().orEmpty()
        }
    }

    fun applyLinkJson(json: JSONObject?) {
        val link = json?.optJSONObject("seat_heat_link") ?: return
        if (link.has("link_enabled")) tempLinkEnabled = link.optBoolean("link_enabled", tempLinkEnabled)
        if (link.has("threshold_c")) {
            val t = link.optDouble("threshold_c", tempThresholdText.toFloatOrNull()?.toDouble() ?: 10.0).toFloat()
            tempThresholdText = t.toString()
        }
        val temp = link.opt("outside_temperature")
        outsideTempText = if (temp == null || temp == JSONObject.NULL) "--" else "${temp}°C"
        linkReason = link.optString("reason")
        AdvancedPrefs.saveSeat(
            context, engineHeatEnabled, engineHeatLevel, tempLinkEnabled,
            tempThresholdText.toFloatOrNull() ?: 10f,
        )
        (temp as? Number)?.let { AdvancedPrefs.saveOutsideTemp(context, it.toFloat()) }
    }

    fun refreshStatus() {
        if (busy) return
        scope.launch {
            busy = true
            statusLine = "正在同步…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 车机直读车况（VHAL: 车外温度 0x11600703 / 转速 0x11600305）
                    val localTemp = CarSignals.readOutsideTemperatureSignal(context)
                    val localRpm = CarSignals.readEngineRpmSignal(context)
                    val api = api()
                    // 远程 API 不接触车机：设备状态由本 APK 探测后上报；上报失败不影响配置拉取
                    runCatching { api.reportDeviceStatus(CarToolsExecutor.deviceStatus(context)) }
                        .onFailure { android.util.Log.w("CarTools", "reportDeviceStatus failed", it) }
                    val link = api.seatHeatLink()
                    val device = api.deviceStatus().optJSONObject("device")
                    val devName = device?.optString("model").orEmpty()
                        .ifBlank { device?.optString("state").orEmpty() }
                    LocalSignals(link, devName, localTemp, localRpm)
                }
            }
            busy = false
            val err = result.exceptionOrNull()
            if (err != null) {
                statusLine = "连接异常"
                message = "刷新失败：${friendlyError(err)}"
            } else {
                val signals = result.getOrThrow()
                applyLinkJson(signals.link)
                // 车机直读优先：读到就显示实车温度，读不到才退回云端值
                val tempValue = signals.temp.value
                if (tempValue != null) {
                    outsideTempText = "${tempValue}°C"
                    outsideTempSource = if (signals.temp.isLive) "车机直读·实时" else "车机直读·静态"
                    AdvancedPrefs.saveOutsideTemp(context, tempValue)
                } else if (outsideTempText != "--") {
                    outsideTempSource = "云端上报"
                }
                engineRpmText = when {
                    signals.rpm.value == null -> "未上报"
                    signals.rpm.isLive -> "${signals.rpm.value!!.toInt()} rpm"
                    else -> "${signals.rpm.value!!.toInt()} rpm（静态）"
                }
                statusLine = "已连接 · 设备 ${signals.devName.ifBlank { "-" }}"
                message = ""
            }
        }
    }

    LaunchedEffect(Unit) {
        val fetched = withContext(Dispatchers.IO) {
            runCatching {
                AdvancedApi(AdvancedPrefs.baseUrl(context), null)
                    .authPolicy()
                    .optBoolean("login_required", true)
            }
        }
        fetched.onSuccess {
            loginRequired = it
            AdvancedPrefs.saveLoginRequired(context, it)
        }.onFailure {
            if (loginRequired == null) loginRequired = true
        }
        policyReady = true
    }
    LaunchedEffect(policyReady, loginRequired, loggedIn) {
        if (!policyReady) return@LaunchedEffect
        val canEnter = loginRequired == false || (loginRequired == true && loggedIn)
        if (canEnter) {
            refreshStatus()
        } else {
            message = ""
        }
    }
    LaunchedEffect(backgroundEnabled) {
        while (backgroundEnabled) {
            syncStatus = AdvancedPrefs.lastSyncStatus(context)
            delay(3000)
        }
    }
    // 从系统无障碍页返回后自动复核按键通道状态（用户点了"详情页/设置页"回来就能看到结果）
    LaunchedEffect(Unit) {
        while (true) {
            keyChannelOn = WheelKeyAccessibilityService.isEnabled(context)
            delay(2000)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp),
    ) {
        CompactPageHeader(title = "高级")
        val policyLoading = !policyReady || loginRequired == null
        val needLogin = loginRequired == true && !loggedIn
        // 操作结果固定在标题下方显示：以前放在列表末尾，点上方按钮后要滚到底才看得到，像是"没保存/没反应"
        if (!policyLoading && !needLogin && message.isNotBlank()) {
            StatusBanner(message, error = isErrorText(message))
            Spacer(Modifier.height(6.dp))
        }
        if (policyLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "正在连接服务…",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (needLogin) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item {
                    LoginPanel(
                        baseUrl = baseUrl,
                        onBaseUrlChange = { baseUrl = it },
                        username = username,
                        onUsernameChange = { username = it },
                        password = password,
                        onPasswordChange = { password = it },
                        busy = busy,
                        error = message,
                        onLogin = {
                            if (busy) return@LoginPanel
                            scope.launch {
                                busy = true
                                message = ""
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        AdvancedPrefs.setBaseUrl(context, baseUrl.trim())
                                        val json = AdvancedApi(baseUrl.trim(), null).login(username.trim(), password)
                                        AdvancedPrefs.saveSession(
                                            context,
                                            username.trim(),
                                            json.optString("access_token"),
                                            json.optLong("expires_in", 28800),
                                        )
                                        true
                                    }
                                }
                                busy = false
                                val err = res.exceptionOrNull()
                                if (err != null) {
                                    message = "登录失败：${friendlyError(err)}"
                                } else {
                                    password = ""
                                    message = ""
                                    statusLine = "正在同步…"
                                    loggedIn = true
                                }
                            }
                        },
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 2.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (loginRequired == true) {
                    item {
                        AccountCard(
                            username = AdvancedPrefs.username(context),
                            baseUrl = baseUrl,
                            status = statusLine,
                            busy = busy,
                            onRefresh = { refreshStatus() },
                            onLogout = {
                                AdvancedPrefs.clearSession(context)
                                loggedIn = false
                                password = ""
                                message = ""
                                statusLine = ""
                            },
                        )
                    }
                }
                item { SectionTitle(code = "06", title = "方向盘", caption = "媒体键 · 快捷键") }
                item {
                    SectionCard("媒体键与快捷键") {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AdvButton("上一首", {
                                runAction("上一首") {
                                    val res = api().wheelMedia("previous")
                                    val channel = CarToolsExecutor.execute(context, res)
                                    "上一首：${channel.ifBlank { "已下发" }}"
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                            AdvButton("下一首", {
                                runAction("下一首") {
                                    val res = api().wheelMedia("next")
                                    val channel = CarToolsExecutor.execute(context, res)
                                    "下一首：${channel.ifBlank { "已下发" }}"
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AdvButton("188 微信键", {
                                runAction("188") {
                                    val res = api().wheelShortcut(188)
                                    CarToolsExecutor.execute(context, res)
                                    "已触发 188 微信键"
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                            AdvButton("189 自定义键", {
                                runAction("189") {
                                    val res = api().wheelShortcut(189)
                                    CarToolsExecutor.execute(context, res)
                                    "已触发 189 自定义键"
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        SwitchRow("接管媒体键", mediaTakeover) {
                            mediaTakeover = it
                            persistWheel() // commit 写盘：advanced_panel.media_takeover
                            MediaKeyDispatcher.resetDebounce()
                            // 开 / 关都通知保活服务重新应用：开 → 注销旧接收器后再注册新的；关 → 注销接收器
                            AdvancedKeepAliveService.start(context)
                            WheelKeyAccessibilityService.requestResync()
                            keyChannelOn = WheelKeyAccessibilityService.isEnabled(context)
                            message = if (it) "媒体键接管已开启（已写盘并重新注册按键接收器）"
                            else "媒体键接管已关闭（已写盘并注销按键接收器）"
                        }
                        Spacer(Modifier.height(4.dp))
                        // 车机只把自己的应用接在方向盘按键上，第三方播放器收不到按键，
                        // 必须靠无障碍在系统层拦键（照车机匣 base.apk 的做法）。
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (keyChannelOn) "按键通道：已开启" else "按键通道：未开启",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                                color = if (keyChannelOn) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.error,
                            )
                            AdvChip("详情页", !keyChannelOn, {
                                WheelKeyAccessibilityService.openDetailSettings(context)
                            })
                            AdvChip("设置页", false, {
                                WheelKeyAccessibilityService.openSettings(context)
                            })
                            AdvChip("重新检测", false, {
                                keyChannelOn = WheelKeyAccessibilityService.isEnabled(context)
                                keyDiag = WheelKeyAccessibilityService.diagnose(context)
                            })
                        }
                        Text(
                            "设置 → 无障碍 → 通用安装：允许后方向盘上/下一曲才能接管（无 root 必须手动开一次）。",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            keyDiag,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.sp, lineHeight = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SwitchRow("转发 189 自定义键", customForwardEnabled) {
                            customForwardEnabled = it
                            persistWheel()
                        }
                        Spacer(Modifier.height(3.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "189 目标",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            AdvChip("座椅加热", customTarget == "seat_heat", {
                                customTarget = "seat_heat"
                                persistWheel()
                            })
                            AdvChip("旋转按钮", customTarget == "rotate", {
                                customTarget = "rotate"
                                persistWheel()
                            })
                        }
                        Spacer(Modifier.height(7.dp))
                        AdvButton("保存方向盘配置", {
                            runAction("保存方向盘配置") {
                                val body = JSONObject()
                                    .put("media_takeover", mediaTakeover)
                                    .put("forward_enabled", forwardEnabled)
                                    .put("wechat_forward_enabled", AdvancedPrefs.wechatForwardEnabled(context))
                                    .put("wechat_target", AdvancedPrefs.wechatTarget(context))
                                    .put("custom_forward_enabled", customForwardEnabled)
                                    .put("custom_target", customTarget)
                                val res = api().putWheelConfig(body)
                                CarToolsExecutor.execute(context, res)
                                "方向盘配置已保存并下发本地"
                            }
                        }, enabled = !busy, compact = true, modifier = Modifier.fillMaxWidth())
                    }
                }

                item { SectionTitle(code = "07", title = "座舱联动", caption = "CabinLink") }
                item {
                    SectionCard("车窗与空调") {
                        SwitchRow("开窗 → 关空调", openWindowCloseAc) {
                            openWindowCloseAc = it
                            AdvancedPrefs.saveCabin(context, openWindowCloseAc, closeWindowOpenAc, openAcCloseWindows, holdSeconds)
                        }
                        SwitchRow("关窗 → 开空调", closeWindowOpenAc) {
                            closeWindowOpenAc = it
                            AdvancedPrefs.saveCabin(context, openWindowCloseAc, closeWindowOpenAc, openAcCloseWindows, holdSeconds)
                        }
                        SwitchRow("开空调 → 关车窗", openAcCloseWindows) {
                            openAcCloseWindows = it
                            AdvancedPrefs.saveCabin(context, openWindowCloseAc, closeWindowOpenAc, openAcCloseWindows, holdSeconds)
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "保持",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            listOf(0, 10, 15, 20, 30, 45, 60).forEach { sec ->
                                AdvChip("${sec}s", holdSeconds == sec, {
                                    holdSeconds = sec
                                    AdvancedPrefs.saveCabin(context, openWindowCloseAc, closeWindowOpenAc, openAcCloseWindows, holdSeconds)
                                })
                            }
                        }
                        Spacer(Modifier.height(7.dp))
                        AdvButton("保存座舱配置", {
                            runAction("保存座舱配置") {
                                val body = JSONObject()
                                    .put("open_window_close_ac", openWindowCloseAc)
                                    .put("close_window_open_ac", closeWindowOpenAc)
                                    .put("open_ac_close_windows", openAcCloseWindows)
                                    .put("hold_seconds", holdSeconds)
                                val res = api().putCabinConfig(body)
                                CarToolsExecutor.execute(context, res)
                                "座舱配置已保存并下发本地"
                            }
                        }, enabled = !busy, compact = true, modifier = Modifier.fillMaxWidth())
                    }
                }

                item { SectionTitle(code = "09", title = "座椅加热联动", caption = "温度 · 转速") }
                item {
                    SectionCard("联动规则") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "室外温度",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    when {
                                        linkReason.isNotBlank() -> linkReason
                                        outsideTempText == "--" -> "尚未获取到室外温度"
                                        outsideTempSource.isNotBlank() -> "室外温度 · $outsideTempSource"
                                        else -> "当前室外温度"
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                outsideTempText,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 20.sp),
                                fontWeight = FontWeight.Bold,
                                color = if (outsideTempText == "--")
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "发动机转速",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    "VHAL ENGINE_RPM 0x11600305",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                engineRpmText,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 20.sp),
                                fontWeight = FontWeight.Bold,
                                color = if (engineRpmText == "--" || engineRpmText == "未上报")
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(9.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            CompactField(
                                label = "上报温度°C",
                                value = tempReportText,
                                onValueChange = { tempReportText = it },
                                placeholder = "如 6.5",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f),
                            )
                            AdvButton("上报", {
                                val v = tempReportText.trim().toFloatOrNull()
                                if (v == null) {
                                    message = "请输入数字温度"
                                } else {
                                    runAction("上报室外温度") {
                                        val json = api().reportOutsideTemperature(v)
                                        applyLinkJson(json)
                                        outsideTempText = "${v}°C"
                                        "室外温度已上报：${v}°C"
                                    }
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f).padding(top = 16.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        SwitchRow("室外温度联动", tempLinkEnabled) { tempLinkEnabled = it }
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactField(
                                label = "阈值°C",
                                value = tempThresholdText,
                                onValueChange = { tempThresholdText = it },
                                placeholder = "10",
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f),
                            )
                            AdvButton("保存联动", {
                                val t = tempThresholdText.trim().toFloatOrNull()
                                if (t == null) {
                                    message = "阈值必须是数字"
                                } else {
                                    runAction("保存温度联动") {
                                        val json = api().putSeatHeatLink(tempLinkEnabled, t)
                                        applyLinkJson(json)
                                        AdvancedPrefs.saveSeat(context, engineHeatEnabled, engineHeatLevel, tempLinkEnabled, t)
                                        "温度联动已保存"
                                    }
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f).padding(top = 16.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        SwitchRow("转速联动座椅加热", engineHeatEnabled) { engineHeatEnabled = it }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "档位",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            (1..3).forEach { lv ->
                                AdvChip("${lv}档", engineHeatLevel == lv, { engineHeatLevel = lv })
                            }
                        }
                        Spacer(Modifier.height(7.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AdvButton("保存座椅配置", {
                                runAction("保存座椅配置") {
                                    val body = JSONObject()
                                        .put("engine_heat_enabled", engineHeatEnabled)
                                        .put("engine_heat_level", engineHeatLevel)
                                    val res = api().putSeatHeatConfig(body)
                                    CarToolsExecutor.execute(context, res)
                                    AdvancedPrefs.saveSeat(
                                        context, engineHeatEnabled, engineHeatLevel,
                                        tempLinkEnabled, tempThresholdText.toFloatOrNull() ?: 10f,
                                    )
                                    "座椅配置已保存并下发本地"
                                }
                            }, enabled = !busy, compact = true, modifier = Modifier.weight(1f))
                            AdvButton("手动档位循环", {
                                runAction("手动档位循环") {
                                    val res = api().seatHeatCycle(false)
                                    CarToolsExecutor.execute(context, res)
                                    res.optString("message").ifBlank { "已触发座椅加热档位循环" }
                                }
                            }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        }
                    }
                }

                item { SectionTitle(code = "SYS", title = "后台保活", caption = "前台服务 · 看门狗") }
                item {
                    SectionCard("后台运行") {
                        SwitchRow("后台保活（常驻通知）", backgroundEnabled) {
                            backgroundEnabled = it
                            AdvancedPrefs.setBackgroundEnabled(context, it)
                            if (it) {
                                AdvancedKeepAliveService.start(context)
                                message = "后台保活已开启"
                            } else {
                                AdvancedKeepAliveService.stop(context)
                                message = "后台保活已关闭"
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "关闭界面后仍在后台运行：前台服务 + 10 分钟看门狗 + 开机自启。",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 14.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(5.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "当前状态：${syncStatus.ifBlank { "等待同步" }}",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LoginPanel(
    baseUrl: String,
    onBaseUrlChange: (String) -> Unit,
    username: String,
    onUsernameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    busy: Boolean,
    error: String,
    onLogin: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                brush = Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.34f),
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f),
                    ),
                ),
                shape = shape,
            )
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f), shape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    "本地控制台",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 20.sp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "登录后管理方向盘、座舱与座椅联动",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        CompactField(
            label = "API 地址",
            value = baseUrl,
            onValueChange = onBaseUrlChange,
            placeholder = "http://192.168.1.10:8090",
            keyboardType = KeyboardType.Uri,
        )
        Spacer(Modifier.height(9.dp))
        CompactField(
            label = "用户名",
            value = username,
            onValueChange = onUsernameChange,
            placeholder = "admin",
        )
        Spacer(Modifier.height(9.dp))
        CompactField(
            label = "密码",
            value = password,
            onValueChange = onPasswordChange,
            placeholder = "输入密码",
            password = true,
        )
        Spacer(Modifier.height(12.dp))
        AdvButton(
            text = if (busy) "登录中…" else "登录",
            onClick = onLogin,
            enabled = !busy,
            compact = true,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().height(36.dp),
        )
        if (error.isNotBlank()) {
            Spacer(Modifier.height(9.dp))
            StatusBanner(error, error = true)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AccountCard(
    username: String,
    baseUrl: String,
    status: String,
    busy: Boolean,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    username.take(1).uppercase().ifBlank { "A" },
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    username.ifBlank { "admin" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    baseUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (status.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(
                                if (status.startsWith("已连接")) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.error
                            ),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        status,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AdvButton(
                text = "刷新",
                onClick = onRefresh,
                enabled = !busy,
                compact = true,
                icon = Icons.Rounded.Refresh,
                primary = false,
                modifier = Modifier.weight(1f),
            )
            AdvButton(
                text = "退出登录",
                onClick = onLogout,
                compact = true,
                icon = Icons.Rounded.Logout,
                primary = false,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StatusBanner(text: String, error: Boolean) {
    val color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.08f))
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 5.dp)
                .size(5.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun isErrorText(text: String): Boolean =
    text.contains("失败") || text.contains("错误") || text.contains("无法") || text.contains("异常")

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SectionTitle(code: String, title: String, caption: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.primaryContainer)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                code,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 11.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Spacer(Modifier.width(7.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(7.dp))
        Text(
            caption,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(10.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                title,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(7.dp))
        content()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        TouchSwitch(checked = checked, onCheckedChange = onChange, compact = true)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CompactField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
        animationSpec = tween(140),
        label = "fieldBorder",
    )
    Column(modifier = modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(3.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    visualTransformation = if (password && !showPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (password) {
                Spacer(Modifier.width(6.dp))
                Text(
                    if (showPassword) "隐藏" else "显示",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showPassword = !showPassword }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                )
            }
        }
    }
}

/** 高级页专用小号按钮：复用全局 Apple 按钮表面，仅保留紧凑尺寸与字号，配色沿用主题。 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AdvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    compact: Boolean = true,
    fontSize: TextUnit = 11.5.sp,
) {
    val fg = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    AppleButtonSurface(
        onClick = onClick,
        enabled = enabled,
        primary = primary,
        modifier = modifier.heightIn(min = 26.dp).defaultMinSize(minWidth = 48.dp),
        shape = RoundedCornerShape(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = fontSize, lineHeight = fontSize * 1.2f),
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 高级页专用小号标签，与小号按钮同高。 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AdvChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppleButtonSurface(
        onClick = onClick,
        primary = selected,
        modifier = modifier.heightIn(min = 22.dp),
        shape = RoundedCornerShape(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * 实体感滑动开关已统一抽取到 ui/components/AppleControls.kt（AppleSwitch / TouchSwitch）。
 */