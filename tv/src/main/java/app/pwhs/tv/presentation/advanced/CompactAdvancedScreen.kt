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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.pwhs.tv.advanced.AdvancedKeepAliveService
import app.pwhs.tv.advanced.AdvancedPrefs
import app.pwhs.tv.advanced.CarSignals
import app.pwhs.tv.advanced.MediaKeyDispatcher
import app.pwhs.tv.advanced.WheelCustomApp
import app.pwhs.tv.advanced.WheelKeyAccessibilityService
import app.pwhs.tv.ui.components.AppleButtonSurface
import app.pwhs.tv.ui.components.CompactPageHeader
import app.pwhs.tv.ui.components.TouchSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 竖屏「高级」页：本地 WebAPI 控制面板。
 * - 登录鉴权（token 与 API 地址持久化到 SharedPreferences）
 * - 功能 6/7/9 控制入口，全部走本地 WebAPI
 * - 后台保活开关：前台服务 + 看门狗 + 开机自启
 */
/** 一次刷新里从车机 VHAL 直读到的本地车况（全部本地实现，不再走 webapi）。 */
private data class LocalSignals(
    val temp: CarSignals.Signal,
    val rpm: CarSignals.Signal,
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CompactAdvancedScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    // 功能 01：方向盘
    var mediaTakeover by remember { mutableStateOf(AdvancedPrefs.mediaTakeover(context)) }
    var keyChannelOn by remember { mutableStateOf(WheelKeyAccessibilityService.isEnabled(context)) }
    val forwardEnabled by remember { mutableStateOf(AdvancedPrefs.forwardEnabled(context)) }
    var customForwardEnabled by remember { mutableStateOf(AdvancedPrefs.customForwardEnabled(context)) }
    var customTarget by remember { mutableStateOf(AdvancedPrefs.customTarget(context)) }
    var customAppPackage by remember { mutableStateOf(WheelCustomApp.selectedPackage(context)) }
    var customAppLabel by remember {
        mutableStateOf(
            AdvancedPrefs.customAppLabel(context).ifBlank {
                WheelCustomApp.labelForPackage(context, customAppPackage)
            },
        )
    }
    // 应用选择弹窗：null=关闭，"custom"=*键映射，"autostart"=自启动
    var pickerMode by remember { mutableStateOf<String?>(null) }
    var userApps by remember { mutableStateOf<List<WheelCustomApp.AppEntry>>(emptyList()) }
    var userAppsLoaded by remember { mutableStateOf(false) }

    // 功能 02：座椅加热 —— 转速≥400 保持 5 秒自动开启座椅加热（1/2/3 档），滑动开关控制执行
    var outsideTempText by remember { mutableStateOf("--") }
    var engineRpmText by remember { mutableStateOf("--") }
    var engineHeatEnabled by remember { mutableStateOf(AdvancedPrefs.engineHeatEnabled(context)) }
    var engineHeatLevel by remember { mutableStateOf(AdvancedPrefs.engineHeatLevel(context).coerceIn(1, 3)) }
    fun persistSeatLink() {
        AdvancedPrefs.saveSeat(
            context,
            engineHeatEnabled,
            engineHeatLevel,
            AdvancedPrefs.tempLinkEnabled(context),
            AdvancedPrefs.tempThreshold(context),
        )
    }

    // 功能 03：自启动（可添加多行；每行：选择应用 / 应用名称 / 滑动开关 / 删除）
    var autoStartRules by remember { mutableStateOf(AdvancedPrefs.autoStartRules(context)) }
    var autoPickerIndex by remember { mutableStateOf(-1) }
    fun persistAutoStart() {
        AdvancedPrefs.saveAutoStartRules(context, autoStartRules)
    }

    // 后台保活
    var backgroundEnabled by remember { mutableStateOf(AdvancedPrefs.backgroundEnabled(context)) }
    // HiCar（内置 OpenHC）：后台保活下方的滑动开关
    var hiCarEnabled by remember { mutableStateOf(AdvancedPrefs.hiCarEnabled(context)) }
    var syncStatus by remember { mutableStateOf(AdvancedPrefs.lastSyncStatus(context)) }

    fun friendlyError(err: Throwable?): String =
        err?.message.orEmpty().ifBlank { err?.javaClass?.simpleName ?: "未知错误" }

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

    fun formatRpm(signal: CarSignals.Signal): String = when {
        signal.value == null -> "未上报"
        signal.isLive -> "${signal.value.toInt()} rpm"
        else -> "${signal.value.toInt()} rpm（静态）"
    }

    /** 全部本地读取车况，不再请求任何 webapi / 登录接口。 */
    fun refreshStatus() {
        if (busy) return
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val localTemp = CarSignals.readOutsideTemperatureSignal(context)
                    val localRpm = CarSignals.readEngineRpmSignal(context)
                    LocalSignals(localTemp, localRpm)
                }
            }
            busy = false
            val err = result.exceptionOrNull()
            if (err != null) {
                message = "读取车况失败：${friendlyError(err)}"
            } else {
                val signals = result.getOrThrow()
                val tempValue = signals.temp.value
                if (tempValue != null) {
                    outsideTempText = "${tempValue}°C"
                    AdvancedPrefs.saveOutsideTemp(context, tempValue)
                } else {
                    outsideTempText = "--"
                }
                engineRpmText = formatRpm(signals.rpm)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshStatus()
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
    // 高级页车况实时刷新：每 5 秒轮询一次最新转速并更新显示
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            val rpmSignal = withContext(Dispatchers.IO) {
                runCatching { CarSignals.readEngineRpmSignal(context) }.getOrNull()
            }
            if (rpmSignal != null) engineRpmText = formatRpm(rpmSignal)
        }
    }

    // 打开应用选择弹窗时加载用户级应用列表
    LaunchedEffect(pickerMode) {
        if (pickerMode != null) {
            userAppsLoaded = false
            userApps = withContext(Dispatchers.IO) {
                runCatching { WheelCustomApp.listUserApps(context) }.getOrDefault(emptyList())
            }
            userAppsLoaded = true
        }
    }

    pickerMode?.let { mode ->
        val pickerSelected = if (mode == "autostart") {
            autoStartRules.getOrNull(autoPickerIndex)?.packageName.orEmpty()
        } else customAppPackage
        AppPickerDialog(
            apps = userApps,
            loaded = userAppsLoaded,
            selectedPackage = pickerSelected,
            title = if (mode == "autostart") "选择自启动应用" else "选择 *键映射应用",
            subtitle = if (mode == "autostart") "仅显示用户安装的应用；开机自动打开该应用"
            else "仅显示用户安装的应用；选择后按方向盘 *键打开该应用",
            onSelect = { app ->
                if (mode == "autostart") {
                    val idx = autoPickerIndex
                    if (idx in autoStartRules.indices) {
                        autoStartRules = autoStartRules.toMutableList().also {
                            it[idx] = it[idx].copy(packageName = app.packageName, label = app.label)
                        }
                        persistAutoStart()
                        message = "自启动应用已设为：${app.label}"
                    }
                } else {
                    customAppPackage = app.packageName
                    customAppLabel = app.label
                    customForwardEnabled = true
                    customTarget = "pkg:${app.packageName}"
                    AdvancedPrefs.saveCustomApp(context, app.packageName, app.label)
                    persistWheel()
                    message = "*键映射已设为：${app.label}（按方向盘 *键打开）"
                }
                pickerMode = null
                autoPickerIndex = -1
            },
            onDismiss = {
                pickerMode = null
                autoPickerIndex = -1
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp),
    ) {
        CompactPageHeader(title = "高级")
        // 本地模式：不再显示登录界面/账号卡片，所有功能在本机直接读取与执行
        if (message.isNotBlank()) {
            StatusBanner(message, error = isErrorText(message))
            Spacer(Modifier.height(6.dp))
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 2.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { SectionTitle(code = "01", title = "方向盘", caption = "媒体键 · 快捷键") }
            item {
                SectionCard("媒体键与快捷键") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AdvButton("上一首", {
                            runAction("上一首") {
                                val channel = MediaKeyDispatcher.dispatchFromUi(context, "previous")
                                "上一首：${channel.ifBlank { "已执行" }}"
                            }
                        }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        AdvButton("下一首", {
                            runAction("下一首") {
                                val channel = MediaKeyDispatcher.dispatchFromUi(context, "next")
                                "下一首：${channel.ifBlank { "已执行" }}"
                            }
                        }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AdvButton("188 微信键", {
                            runAction("188 微信键") {
                                WheelCustomApp.triggerWeChatKey(context, "ui-button")
                            }
                        }, enabled = !busy, compact = true, primary = false, modifier = Modifier.weight(1f))
                        AdvButton("*键映射", {
                            pickerMode = "custom"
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
                    // 原「详情页 / 设置页 / 重新检测」三个按钮实测本车机无效（无系统无障碍设置页：
                    // 详情页无 Activity 解析，设置页落到 frameworkpackagestubs 空壳），已删除。
                    Text(
                        if (keyChannelOn) "按键通道：已开启" else "按键通道：未开启",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                        color = if (keyChannelOn) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Ranger 国产 游骑侠 专用功能",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SwitchRow("转发 *键映射", customForwardEnabled) {
                        customForwardEnabled = it
                        persistWheel()
                    }
                    Spacer(Modifier.height(3.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "*键映射",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AdvButton(
                            "选择应用",
                            { pickerMode = "custom" },
                            enabled = !busy,
                            compact = true,
                            primary = false,
                        )
                        Text(
                            "当前：${customAppLabel.ifBlank { "未选择" }}",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            fontWeight = if (customAppLabel.isBlank()) FontWeight.Normal else FontWeight.SemiBold,
                            color = if (customAppLabel.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    AdvButton("保存方向盘配置", {
                        runAction("保存方向盘配置") {
                            persistWheel()
                            "方向盘配置已保存（本地）"
                        }
                    }, enabled = !busy, compact = true, modifier = Modifier.fillMaxWidth())
                }
            }

item { SectionTitle(code = "02", title = "座椅加热", caption = "转速 · 自动加热") }
                item {
                    SectionCard("转速联动") {
                        // 车况一行显示：室外温度 xx°  发动机转速 xxxx
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "室外温度",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                outsideTempText,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, lineHeight = 18.sp),
                                fontWeight = FontWeight.Bold,
                                color = if (outsideTempText == "--") MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "发动机转速",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                engineRpmText,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, lineHeight = 18.sp),
                                fontWeight = FontWeight.Bold,
                                color = if (engineRpmText == "--" || engineRpmText == "未上报")
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(7.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "启动自动座椅加热",
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    if (engineHeatEnabled) "启动自动开启座椅加热 ${engineHeatLevel} 档"
                                    else "已关闭：不执行自动座椅加热",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.5.sp, lineHeight = 13.sp),
                                    color = if (engineHeatEnabled) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TouchSwitch(
                                checked = engineHeatEnabled,
                                onCheckedChange = { on ->
                                    engineHeatEnabled = on
                                    persistSeatLink()
                                    if (on) {
                                        AdvancedKeepAliveService.start(context)
                                        message = "座椅加热已开启：启动自动开启座椅加热 ${engineHeatLevel} 档"
                                    } else {
                                        message = "座椅加热已关闭，不执行"
                                    }
                                },
                                compact = true,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "联动车机座椅加热开关",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            (1..3).forEach { lv ->
                                AdvChip("${lv}档", engineHeatLevel == lv, {
                                    engineHeatLevel = lv
                                    persistSeatLink()
                                    message = "座椅加热档位：${lv}档"
                                })
                            }
                        }
                    }
                }
                item { SectionTitle(code = "03", title = "自启动", caption = "开机自动打开应用") }
                item {
                    SectionCard("自启动应用") {
                        autoStartRules.forEachIndexed { idx, rule ->
                            if (idx > 0) Spacer(Modifier.height(5.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AdvButton(
                                    "选择应用",
                                    {
                                        autoPickerIndex = idx
                                        pickerMode = "autostart"
                                    },
                                    enabled = !busy,
                                    compact = true,
                                    primary = false,
                                )
                                Text(
                                    rule.label.ifBlank { rule.packageName.ifBlank { "未选择" } },
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                    fontWeight = if (rule.label.isBlank() && rule.packageName.isBlank()) FontWeight.Normal else FontWeight.SemiBold,
                                    color = if (rule.label.isBlank() && rule.packageName.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TouchSwitch(
                                    checked = rule.enabled,
                                    onCheckedChange = { on ->
                                        autoStartRules = autoStartRules.toMutableList().also {
                                            it[idx] = it[idx].copy(enabled = on)
                                        }
                                        persistAutoStart()
                                        val name = rule.label.ifBlank { rule.packageName.ifBlank { "未选择应用" } }
                                        message = if (on) "自启动已开启：$name" else "自启动已关闭：$name"
                                    },
                                    compact = true,
                                )
                                AdvButton(
                                    "删除",
                                    {
                                        val removed = rule
                                        autoStartRules = autoStartRules.toMutableList().also { it.removeAt(idx) }
                                        persistAutoStart()
                                        val name = removed.label.ifBlank { removed.packageName.ifBlank { "未选择应用" } }
                                        message = "已删除自启动项：$name"
                                    },
                                    enabled = !busy,
                                    compact = true,
                                    primary = false,
                                )
                            }
                        }
                        if (autoStartRules.isNotEmpty()) Spacer(Modifier.height(6.dp))
                        AdvButton(
                            "添加",
                            {
                                autoStartRules = autoStartRules + AdvancedPrefs.AutoStartRule("", "", true)
                                persistAutoStart()
                                message = "已添加自启动项，请点击选择应用"
                            },
                            enabled = !busy,
                            compact = true,
                            primary = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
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
                        Spacer(Modifier.height(3.dp))
                        SwitchRow("HiCar", hiCarEnabled) {
                            hiCarEnabled = it
                            if (it) {
                                app.pwhs.tv.advanced.HiCarBridge.enable(context)
                                message = "HiCar 已开启"
                            } else {
                                app.pwhs.tv.advanced.HiCarBridge.disable(context)
                                message = "HiCar 已关闭"
                            }
                            syncStatus = AdvancedPrefs.lastSyncStatus(context)
                        }
                        if (hiCarEnabled) {
                            Spacer(Modifier.height(4.dp))
                            AdvButton(
                                "打开 HiCar 连接界面",
                                {
                                    app.pwhs.tv.advanced.HiCarBridge.openUi(context)
                                    message = "已打开 HiCar 连接界面"
                                },
                                enabled = !busy,
                                compact = true,
                                primary = false,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "关闭界面后仍在后台运行：前台服务 + 10 分钟看门狗 + 开机自启。HiCar 开启后，方向盘媒体键优先转给已连接的 HiCar 手机，未连接时仍由本地媒体切换处理。",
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
        if (label.isNotBlank()) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(3.dp))
        }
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

/** 应用选择弹窗：*键映射 / 自启动共用。 */
@Composable
private fun AppPickerDialog(
    apps: List<WheelCustomApp.AppEntry>,
    loaded: Boolean,
    selectedPackage: String,
    title: String,
    subtitle: String,
    onSelect: (WheelCustomApp.AppEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 540.dp)
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(14.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.5.sp, lineHeight = 13.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            when {
                !loaded -> Box(
                    modifier = Modifier.fillMaxWidth().height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "正在读取应用列表…",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                apps.isEmpty() -> Box(
                    modifier = Modifier.fillMaxWidth().height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "未找到用户安装的应用",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 430.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(apps, key = { it.packageName }) { app ->
                        val selected = app.packageName == selectedPackage
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                )
                                .clickable { onSelect(app) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    app.label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    app.packageName,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "当前",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            AdvButton(
                "取消",
                onDismiss,
                primary = false,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 实体感滑动开关已统一抽取到 ui/components/AppleControls.kt（AppleSwitch / TouchSwitch）。
 */
