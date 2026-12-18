package app.pwhs.tv.presentation.settings

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pwhs.tv.util.LocaleHelper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.pwhs.tv.R
import app.pwhs.tv.ui.components.QrCode

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness4
import androidx.compose.material.icons.filled.Brightness7
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Shield
import androidx.tv.material3.Icon
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.pwhs.core.data.local.SharedPrefsKeys
import app.pwhs.core.data.local.dataStore
import app.pwhs.core.domain.AppThemePreset
import app.pwhs.core.domain.ThemeMode
import app.pwhs.core.util.RootShell
import app.pwhs.tv.advanced.AdvancedPrefs
import app.pwhs.tv.advanced.AppUpdater
import app.pwhs.tv.ui.theme.accentSwatchColor
import app.pwhs.tv.ui.components.TouchBox
import app.pwhs.tv.ui.components.TouchSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val REPO_URL = "极致玩家俱乐部 重构 QQ 133205"


/**
 * Settings/About for the TV app. Modernized with premium Surface effects and Theme selection.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    var showLanguageScreen by remember { mutableStateOf(false) }
    var showInstallOptions by remember { mutableStateOf(false) }

    if (showLanguageScreen) {
        LanguageScreen(onBack = { showLanguageScreen = false })
        return
    }
    if (showInstallOptions) {
        InstallOptionsScreen(onBack = { showInstallOptions = false })
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }
    val versionCode = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }.getOrNull() ?: 0L
    }
    var updateInfo by remember { mutableStateOf<AppUpdater.VersionInfo?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableStateOf(0) }
    var updateMessage by remember { mutableStateOf("") }

    val themeModeName by context.dataStore.data
        .map { it[stringPreferencesKey("theme_mode")] ?: ThemeMode.System.name }
        .collectAsState(initial = ThemeMode.System.name)

    val themePresetName by context.dataStore.data
        .map { it[stringPreferencesKey("theme_preset")] ?: AppThemePreset.Orange.name }
        .collectAsState(initial = AppThemePreset.Orange.name)

    val compact = app.pwhs.tv.LocalTvCompactLayout.current

    // 版本 API 只在竖屏紧凑版检查，TV 版保持原样
    LaunchedEffect(compact) {
        if (!compact) return@LaunchedEffect
        updateChecking = true
        val res = withContext(Dispatchers.IO) {
            runCatching {
                AppUpdater.checkVersion(
                    AdvancedPrefs.baseUrl(context),
                    context.packageName,
                    versionCode,
                )
            }
        }
        updateChecking = false
        val info = res.getOrNull()
        if (info != null && AppUpdater.isNewer(info, versionCode)) {
            updateInfo = info
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = if (compact) 12.dp else 48.dp),
        contentPadding = PaddingValues(
            top = if (compact) 10.dp else 32.dp,
            bottom = if (compact) 14.dp else 48.dp
        ),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 16.dp),
    ) {
        item {
            if (compact) {
                app.pwhs.tv.ui.components.CompactPageHeader(
                    title = stringResource(R.string.tv_settings_title),
                )
            } else {
                Text(
                    stringResource(R.string.tv_settings_title),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        // ── Appearance ────────────────────────────────────────────────────────
        item { SectionHeader(stringResource(R.string.tv_settings_section_appearance), Icons.Default.Palette) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp)) {
                ThemeOptionCard(
                    selected = themeModeName == ThemeMode.System.name,
                    label = if (compact) "跟随系统" else "System",
                    icon = Icons.Default.BrightnessAuto,
                    onClick = {
                        scope.launch {
                            context.dataStore.edit { it[stringPreferencesKey("theme_mode")] = ThemeMode.System.name }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                ThemeOptionCard(
                    selected = themeModeName == ThemeMode.Light.name,
                    label = if (compact) "浅色" else "Light",
                    icon = Icons.Default.Brightness7,
                    onClick = {
                        scope.launch {
                            context.dataStore.edit { it[stringPreferencesKey("theme_mode")] = ThemeMode.Light.name }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                ThemeOptionCard(
                    selected = themeModeName == ThemeMode.Dark.name,
                    label = if (compact) "深色" else "Dark",
                    icon = Icons.Default.Brightness4,
                    onClick = {
                        scope.launch {
                            context.dataStore.edit { it[stringPreferencesKey("theme_mode")] = ThemeMode.Dark.name }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        // Accent color presets (parity with mobile; persisted to the shared theme_preset key).
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp)) {
                AppThemePreset.entries.forEach { preset ->
                    AccentSwatch(
                        color = accentSwatchColor(preset),
                        selected = themePresetName == preset.name,
                        onClick = {
                            scope.launch {
                                context.dataStore.edit { it[stringPreferencesKey("theme_preset")] = preset.name }
                            }
                        },
                    )
                }
            }
        }

        // ── Language ────────────────────────────────────────────────────────
        item { SectionHeader(stringResource(R.string.tv_settings_section_language), Icons.Default.Language) }
        item {
            val currentLanguage = remember {
                val tag = LocaleHelper.getStoredLanguage(context)
                if (tag.isEmpty()) "System Default" else tag.uppercase()
            }
            SettingsCard(onClick = { showLanguageScreen = true }) {
                TitleValue(
                    if (compact) "语言" else "Language",
                    if (compact && currentLanguage == "System Default") "跟随系统" else currentLanguage
                )
            }
        }

        // ── Installation & Security ──────────────────────────────────────────
        item { SectionHeader(stringResource(R.string.tv_settings_section_install), Icons.Default.Shield) }
        item {
            SettingsCard(onClick = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }) {
                TitleValue(
                    stringResource(R.string.tv_settings_allow_installs_title),
                    stringResource(R.string.tv_settings_allow_installs_subtitle)
                )
            }
        }
        item {
            // Probing root here surfaces the device's grant prompt once; the result is cached.
            val rootAvailable by produceState<Boolean?>(initialValue = null) {
                value = RootShell.isAvailable()
            }
            val silentEnabled by context.dataStore.data
                .map { it[SharedPrefsKeys.ROOT_SILENT_INSTALL] ?: true }
                .collectAsState(initial = true)
            SettingsCard(enabled = rootAvailable == true, onClick = {
                scope.launch {
                    context.dataStore.edit { it[SharedPrefsKeys.ROOT_SILENT_INSTALL] = !silentEnabled }
                }
            }) {
                TitleValue(
                    stringResource(R.string.tv_settings_silent_install_title),
                    if (silentEnabled) stringResource(R.string.tv_settings_silent_install_on)
                    else stringResource(R.string.tv_settings_silent_install_off)
                )
                Spacer(Modifier.height(if (compact) 3.dp else 8.dp))
                Text(
                    text = when (rootAvailable) {
                        null -> stringResource(R.string.tv_settings_checking_root)
                        true -> stringResource(R.string.tv_settings_root_available)
                        else -> stringResource(R.string.tv_settings_root_unavailable)
                    },
                    style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp) else MaterialTheme.typography.bodyMedium,
                    color = if (rootAvailable == false) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary
                )
            }
        }

        item { ShizukuSetting() }
        item {
            SettingsCard(onClick = { showInstallOptions = true }) {
                TitleValue(
                    if (compact) "安装选项" else "Install options",
                    if (compact) "配置 Shizuku 与 Root 参数" else "Configure Shizuku and Root flags"
                )
            }
        }

        // ── Device Info ──────────────────────────────────────────────────────
        item { SectionHeader(stringResource(R.string.tv_settings_section_device), Icons.Default.Devices) }
        item {
            SettingsCard(onClick = {}) {
                TitleValue(
                    stringResource(R.string.tv_settings_device_title),
                    stringResource(
                        R.string.tv_settings_device_info,
                        Build.MANUFACTURER,
                        Build.MODEL,
                        Build.VERSION.RELEASE,
                        Build.VERSION.SDK_INT
                    ),
                )
            }
        }

        // ── Project ──────────────────────────────────────────────────────────
        item { SectionHeader(stringResource(R.string.tv_settings_section_project), Icons.Default.Info) }
        item {
            SettingsCard(onClick = {}) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.tv_settings_open_source_title),
                        style = if (compact) MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp, lineHeight = 17.sp) else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(if (compact) 3.dp else 8.dp))
                    Text(
                        REPO_URL,
                        style = if (compact) MaterialTheme.typography.bodyMedium.copy(fontSize = 11.5.sp, lineHeight = 15.sp) else MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // ── About ────────────────────────────────────────────────────────────
        item { SectionHeader(stringResource(R.string.tv_settings_section_about), Icons.Default.Info) }
        item {
            SettingsCard(onClick = {}) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.logo),
                        contentDescription = null,
                        modifier = Modifier
                            .size(if (compact) 44.dp else 80.dp)
                            .clip(RoundedCornerShape(16.dp)),
                    )
                    Spacer(Modifier.width(if (compact) 10.dp else 24.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.tv_settings_app_name),
                            style = if (compact) MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp, lineHeight = 17.sp) else MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            stringResource(R.string.tv_settings_app_tagline),
                            style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp) else MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (version.isNotBlank()) {
                            Text(
                                stringResource(R.string.tv_settings_version, version),
                                style = if (compact) MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp) else MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        if (compact) {
                            val info = updateInfo
                            when {
                                updateDownloading -> Text(
                                    "正在下载更新 ${updateProgress}%",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                                info != null -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(top = 4.dp),
                                ) {
                                    Text(
                                        "发现新版本 ${info.versionName}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TouchBox(
                                        onClick = {
                                            if (updateDownloading) return@TouchBox
                                            updateDownloading = true
                                            updateProgress = 0
                                            updateMessage = ""
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        AppUpdater.downloadApk(context, info.downloadUrl) { p ->
                                                            updateProgress = p
                                                        }
                                                    }
                                                }
                                                updateDownloading = false
                                                val file = res.getOrNull()
                                                if (file != null) {
                                                    val opened = AppUpdater.installApk(context, file)
                                                    updateMessage = if (opened) "" else "请允许安装未知应用后重新点击更新"
                                                } else {
                                                    updateMessage = "下载失败：${res.exceptionOrNull()?.message}"
                                                }
                                            }
                                        },
                                        modifier = Modifier.height(24.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        backgroundColor = MaterialTheme.colorScheme.primary,
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            "更新",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.padding(horizontal = 10.dp),
                                        )
                                    }
                                }
                                updateMessage.isNotBlank() -> Text(
                                    updateMessage,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                                updateChecking -> Text(
                                    "检查更新中…",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AccentSwatch(color: Color, selected: Boolean, onClick: () -> Unit) {
    val shape = CircleShape
    val compact = app.pwhs.tv.LocalTvCompactLayout.current
    var focused by remember { mutableStateOf(false) }
    if (compact) {
        TouchBox(
            onClick = onClick,
            modifier = Modifier.size(32.dp),
            shape = CircleShape,
            backgroundColor = color,
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        return
    }
    Surface(
        onClick = onClick,
        modifier = Modifier
            .size(if (compact) 48.dp else 64.dp)
            .onFocusChanged { focused = it.isFocused }
            .border(if (focused) 3.dp else 0.dp, Color.White, shape)
            .clip(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = color, focusedContainerColor = color),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(if (compact) 24.dp else 32.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ThemeOptionCard(
    selected: Boolean,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    val compact = app.pwhs.tv.LocalTvCompactLayout.current
    if (compact) {
        val fg = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
        TouchBox(
            onClick = onClick,
            modifier = modifier.height(54.dp),
            shape = RoundedCornerShape(12.dp),
            backgroundColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                Spacer(Modifier.height(2.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
                    fontWeight = FontWeight.Bold,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
        return
    }
    Surface(
        onClick = onClick,
        modifier = modifier.clip(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            focusedContainerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.primary.copy(alpha = 0.82f),
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            focusedContentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimary
        )
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 10.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(if (compact) 24.dp else 32.dp))
            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
            Text(
                label,
                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SettingsCard(enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val colors = ClickableSurfaceDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            focusedContentColor = MaterialTheme.colorScheme.onSurface
        )
    val compact = app.pwhs.tv.LocalTvCompactLayout.current
    if (compact) {
        val bg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        val body: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp)) { content() }
        }
        if (enabled) {
            TouchBox(
                onClick = onClick,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                backgroundColor = bg,
            ) { body() }
        } else {
            Box(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg)
            ) { body() }
        }
        return
    }
    val cardPadding = 24.dp
    val body: @Composable () -> Unit = { Column(Modifier.padding(cardPadding)) { content() } }
    if (enabled) {
        Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().clip(shape), scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f), shape = ClickableSurfaceDefaults.shape(shape), colors = colors) { body() }
    } else {
        Surface(modifier = Modifier.fillMaxWidth().clip(shape)) { body() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TitleValue(title: String, value: String) {
    val compact = app.pwhs.tv.LocalTvCompactLayout.current
    Text(
        title,
        style = if (compact) MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp, lineHeight = 17.sp) else MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
    )
    Spacer(Modifier.height(if (compact) 2.dp else 4.dp))
    Text(
        value,
        style = if (compact) MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp, lineHeight = 14.sp) else MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SectionHeader(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val compactHeader = app.pwhs.tv.LocalTvCompactLayout.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = if (compactHeader) 8.dp else 16.dp, bottom = if (compactHeader) 2.dp else 4.dp, start = 4.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(if (compactHeader) 15.dp else 20.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(if (compactHeader) 7.dp else 12.dp))
        Text(
            text = text,
            style = if (compactHeader) MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp, lineHeight = 15.sp) else MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
        )
    }
}
