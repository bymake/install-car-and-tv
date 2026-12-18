package app.pwhs.tv.presentation.advanced

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.pwhs.tv.advanced.AdvancedApi
import app.pwhs.tv.advanced.AdvancedKeepAliveService
import app.pwhs.tv.advanced.AdvancedPrefs
import app.pwhs.tv.ui.components.CompactPageHeader
import app.pwhs.tv.ui.components.TouchButton
import app.pwhs.tv.ui.components.TouchChip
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
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CompactAdvancedScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loggedIn by remember { mutableStateOf(AdvancedPrefs.isLoggedIn(context)) }
    var baseUrl by remember { mutableStateOf(AdvancedPrefs.baseUrl(context)) }
    var username by remember { mutableStateOf(AdvancedPrefs.username(context).ifBlank { "admin" }) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    // 功能 6
    var mediaTakeover by remember { mutableStateOf(AdvancedPrefs.mediaTakeover(context)) }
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
    var linkReason by remember { mutableStateOf("") }

    // 后台保活
    var backgroundEnabled by remember { mutableStateOf(AdvancedPrefs.backgroundEnabled(context)) }
    var syncStatus by remember { mutableStateOf(AdvancedPrefs.lastSyncStatus(context)) }

    fun api(): AdvancedApi = AdvancedApi(AdvancedPrefs.baseUrl(context), AdvancedPrefs.token(context))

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
            message = if (err != null) "$label 失败：${err.message}" else result.getOrNull().orEmpty()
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
        runAction("刷新") {
            val api = api()
            val link = api.seatHeatLink()
            applyLinkJson(link)
            val device = api.deviceStatus().optJSONObject("device")
            val state = device?.optString("state").orEmpty()
            "已连接 · 设备 $state"
        }
    }

    LaunchedEffect(loggedIn) {
        if (loggedIn) refreshStatus()
    }
    LaunchedEffect(backgroundEnabled) {
        while (backgroundEnabled) {
            syncStatus = AdvancedPrefs.lastSyncStatus(context)
            delay(3000)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp),
    ) {
        CompactPageHeader(title = "高级")
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!loggedIn) {
                item {
                    SectionCard("连接本地 API") {
                        CompactField("API 地址", baseUrl, { baseUrl = it }, "http://192.168.1.10:8090")
                        Spacer(Modifier.height(6.dp))
                        CompactField("用户名", username, { username = it }, "admin")
                        Spacer(Modifier.height(6.dp))
                        CompactField("密码", password, { password = it }, "密码", password = true)
                        Spacer(Modifier.height(8.dp))
                        TouchButton(
                            text = if (busy) "登录中…" else "登录",
                            onClick = {
                                if (busy) return@TouchButton
                                scope.launch {
                                    busy = true
                                    message = "登录中…"
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching {
                                            AdvancedPrefs.setBaseUrl(context, baseUrl)
                                            val json = AdvancedApi(baseUrl, null).login(username.trim(), password)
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
                                        message = "登录失败：${err.message}"
                                    } else {
                                        loggedIn = true
                                        message = "登录成功"
                                    }
                                }
                            },
                            enabled = !busy,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                item {
                    SectionCard("账号与连接") {
                        Text(
                            "${AdvancedPrefs.username(context)} · $baseUrl",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TouchButton(
                                text = "刷新",
                                onClick = { refreshStatus() },
                                enabled = !busy,
                                compact = true,
                                icon = Icons.Rounded.Refresh,
                                primary = false,
                                modifier = Modifier.weight(1f),
                            )
                            TouchButton(
                                text = "退出登录",
                                onClick = {
                                    AdvancedPrefs.clearSession(context)
                                    loggedIn = false
                                    message = "已退出登录"
                                },
                                compact = true,
                                icon = Icons.Rounded.Logout,
                                primary = false,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            item { SectionTitle("方向盘 · 功能 6") }
            item {
                SectionCard("媒体键与快捷键") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TouchButton("上一首", {
                            runAction("上一首") { api().wheelMedia("previous").optString("ok") }
                        }, enabled = loggedIn && !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        TouchButton("下一首", {
                            runAction("下一首") { api().wheelMedia("next").optString("ok") }
                        }, enabled = loggedIn && !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TouchButton("188 微信键", {
                            runAction("188") { api().wheelShortcut(188).optString("ok") }
                        }, enabled = loggedIn && !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        TouchButton("189 自定义键", {
                            runAction("189") { api().wheelShortcut(189).optString("ok") }
                        }, enabled = loggedIn && !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    SwitchRow("接管媒体键", mediaTakeover) {
                        mediaTakeover = it
                        persistWheel()
                    }
                    SwitchRow("转发 189 自定义键", customForwardEnabled) {
                        customForwardEnabled = it
                        persistWheel()
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "189 目标",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TouchChip("座椅加热", customTarget == "seat_heat", {
                            customTarget = "seat_heat"
                            persistWheel()
                        })
                        TouchChip("旋转按钮", customTarget == "rotate", {
                            customTarget = "rotate"
                            persistWheel()
                        })
                    }
                    Spacer(Modifier.height(6.dp))
                    TouchButton("保存方向盘配置", {
                        runAction("保存方向盘配置") {
                            val body = JSONObject()
                                .put("media_takeover", mediaTakeover)
                                .put("forward_enabled", forwardEnabled)
                                .put("wechat_forward_enabled", AdvancedPrefs.wechatForwardEnabled(context))
                                .put("wechat_target", AdvancedPrefs.wechatTarget(context))
                                .put("custom_forward_enabled", customForwardEnabled)
                                .put("custom_target", customTarget)
                            api().putWheelConfig(body)
                            "方向盘配置已保存"
                        }
                    }, enabled = loggedIn && !busy, compact = true, modifier = Modifier.fillMaxWidth())
                }
            }

            item { SectionTitle("座舱联动 · 功能 7") }
            item {
                SectionCard("CabinLink") {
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
                            TouchChip("${sec}s", holdSeconds == sec, {
                                holdSeconds = sec
                                AdvancedPrefs.saveCabin(context, openWindowCloseAc, closeWindowOpenAc, openAcCloseWindows, holdSeconds)
                            })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    TouchButton("保存座舱配置", {
                        runAction("保存座舱配置") {
                            val body = JSONObject()
                                .put("open_window_close_ac", openWindowCloseAc)
                                .put("close_window_open_ac", closeWindowOpenAc)
                                .put("open_ac_close_windows", openAcCloseWindows)
                                .put("hold_seconds", holdSeconds)
                            api().putCabinConfig(body)
                            "座舱配置已保存"
                        }
                    }, enabled = loggedIn && !busy, compact = true, modifier = Modifier.fillMaxWidth())
                }
            }

            item { SectionTitle("座椅加热联动 · 功能 9") }
            item {
                SectionCard("温度联动与转速联动") {
                    Text(
                        "室外温度：$outsideTempText" + if (linkReason.isNotBlank()) "  · $linkReason" else "",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        CompactField(
                            label = "上报温度°C",
                            value = tempReportText,
                            onValueChange = { tempReportText = it },
                            placeholder = "如 6.5",
                            keyboardType = KeyboardType.Decimal,
                            modifier = Modifier.weight(1f),
                        )
                        TouchButton("上报", {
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
                        }, enabled = loggedIn && !busy, compact = true, modifier = Modifier.weight(0.5f))
                    }
                    Spacer(Modifier.height(6.dp))
                    SwitchRow("室外温度联动", tempLinkEnabled) { tempLinkEnabled = it }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactField(
                            label = "阈值°C",
                            value = tempThresholdText,
                            onValueChange = { tempThresholdText = it },
                            placeholder = "10",
                            keyboardType = KeyboardType.Decimal,
                            modifier = Modifier.weight(1f),
                        )
                        TouchButton("保存联动", {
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
                        }, enabled = loggedIn && !busy, compact = true, modifier = Modifier.weight(0.8f))
                    }
                    Spacer(Modifier.height(6.dp))
                    SwitchRow("转速联动座椅加热", engineHeatEnabled) { engineHeatEnabled = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "档位",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        (1..3).forEach { lv ->
                            TouchChip("${lv}档", engineHeatLevel == lv, { engineHeatLevel = lv })
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TouchButton("保存座椅配置", {
                            runAction("保存座椅配置") {
                                val body = JSONObject()
                                    .put("engine_heat_enabled", engineHeatEnabled)
                                    .put("engine_heat_level", engineHeatLevel)
                                api().putSeatHeatConfig(body)
                                AdvancedPrefs.saveSeat(
                                    context, engineHeatEnabled, engineHeatLevel,
                                    tempLinkEnabled, tempThresholdText.toFloatOrNull() ?: 10f,
                                )
                                "座椅配置已保存"
                            }
                        }, enabled = loggedIn && !busy, compact = true, modifier = Modifier.weight(1f))
                        TouchButton("手动档位循环", {
                            runAction("手动档位循环") {
                                api().seatHeatCycle(false)
                                "已触发座椅加热档位循环"
                            }
                        }, enabled = loggedIn && !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                    }
                }
            }

            item { SectionTitle("后台保活") }
            item {
                SectionCard("持久化 · 前台服务 · 看门狗") {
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
                    Text(
                        "配置保存在本机 SharedPreferences；前台服务 + 10 分钟看门狗 + 开机自启。" +
                            "当前状态：" + syncStatus.ifBlank { "等待同步" },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (message.isNotBlank()) {
                item {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = if (message.contains("失败")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
            .padding(10.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp, lineHeight = 14.sp),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        TouchSwitch(checked = checked, onCheckedChange = onChange)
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
    Column(modifier = modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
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
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}