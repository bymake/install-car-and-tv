package app.pwhs.tv.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Switch
import app.pwhs.core.data.local.SharedPrefsKeys
import app.pwhs.core.data.local.dataStore
import app.pwhs.core.util.RootShell
import app.pwhs.tv.install.TvShizuku
import app.pwhs.tv.ui.components.AppleButtonSurface
import app.pwhs.tv.ui.components.TouchBox
import app.pwhs.tv.ui.components.TouchSwitch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun InstallOptionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by context.dataStore.data.collectAsState(initial = null)
    val rootReady by produceState<Boolean?>(initialValue = null) { value = RootShell.isAvailable() }
    val shizukuStatus by produceState(initialValue = TvShizuku.Status.Stopped) {
        value = TvShizuku.status(context)
    }
    val shizukuReady = shizukuStatus == TvShizuku.Status.Ready
    val root = prefs?.let { it[SharedPrefsKeys.TV_ROOT_REPLACE] ?: true } ?: true
    val shizuku = prefs?.let { it[SharedPrefsKeys.TV_SHIZUKU_REPLACE] ?: true } ?: true
    fun set(key: androidx.datastore.preferences.core.Preferences.Key<Boolean>, value: Boolean) = scope.launch {
        context.dataStore.updateData { it.toMutablePreferences().apply { this[key] = value } }
    }
    val compact = app.pwhs.tv.LocalTvCompactLayout.current
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = if (compact) 12.dp else 48.dp),
        contentPadding = PaddingValues(if (compact) 10.dp else 32.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)
    ) {
        item {
            if (compact) {
                AppleButtonSurface(
                    onClick = onBack,
                    primary = false,
                    modifier = Modifier.size(42.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.ArrowBack, "Back", modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                }
            } else {
                AppleButtonSurface(
                    onClick = onBack,
                    primary = false,
                    modifier = Modifier.size(56.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.ArrowBack, "Back", modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        item {
            Text(
                if (compact) "安装选项" else "Install options",
                style = if (compact) MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp, lineHeight = 21.sp) else MaterialTheme.typography.displaySmall,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
        }
        item {
            Text(
                if (compact) "以下选项分别保存，适用于 Shizuku 与 Root。" else "These options are stored separately for Shizuku and Root.",
                style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp) else MaterialTheme.typography.bodyLarge
            )
        }
        item { Text("Shizuku", style = if (compact) MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, lineHeight = 18.sp) else MaterialTheme.typography.headlineSmall) }
        item {
            Text(
                if (shizukuReady) "已就绪" else "不可用 — 请先启动 Shizuku 并授予权限",
                style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp) else MaterialTheme.typography.bodyMedium
            )
        }
        item { OptionRow(if (compact) "覆盖安装" else "Replace existing", shizuku, shizukuReady) { set(SharedPrefsKeys.TV_SHIZUKU_REPLACE, !shizuku) } }
        item { OptionRow(if (compact) "允许降级" else "Allow downgrade", prefs?.get(SharedPrefsKeys.TV_SHIZUKU_DOWNGRADE) ?: false, shizukuReady) { set(SharedPrefsKeys.TV_SHIZUKU_DOWNGRADE, !(prefs?.get(SharedPrefsKeys.TV_SHIZUKU_DOWNGRADE) ?: false)) } }
        item { OptionRow(if (compact) "授予所有请求的权限" else "Grant all requested permissions", prefs?.get(SharedPrefsKeys.TV_SHIZUKU_GRANT) ?: false, shizukuReady) { set(SharedPrefsKeys.TV_SHIZUKU_GRANT, !(prefs?.get(SharedPrefsKeys.TV_SHIZUKU_GRANT) ?: false)) } }
        item { OptionRow(if (compact) "允许测试包" else "Allow test APKs", prefs?.get(SharedPrefsKeys.TV_SHIZUKU_TEST) ?: false, shizukuReady) { set(SharedPrefsKeys.TV_SHIZUKU_TEST, !(prefs?.get(SharedPrefsKeys.TV_SHIZUKU_TEST) ?: false)) } }
        item { OptionRow(if (compact) "为所有用户安装" else "Install for all users", prefs?.get(SharedPrefsKeys.TV_SHIZUKU_ALL_USERS) ?: false, shizukuReady) { set(SharedPrefsKeys.TV_SHIZUKU_ALL_USERS, !(prefs?.get(SharedPrefsKeys.TV_SHIZUKU_ALL_USERS) ?: false)) } }
        item { Text("Root", style = if (compact) MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, lineHeight = 18.sp) else MaterialTheme.typography.headlineSmall) }
        item {
            Text(
                if (rootReady == true) "已就绪" else "不可用 — 请先授予 Root 权限",
                style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp) else MaterialTheme.typography.bodyMedium
            )
        }
        item { OptionRow(if (compact) "覆盖安装" else "Replace existing", root, rootReady == true) { set(SharedPrefsKeys.TV_ROOT_REPLACE, !root) } }
        item { OptionRow(if (compact) "允许降级" else "Allow downgrade", prefs?.get(SharedPrefsKeys.TV_ROOT_DOWNGRADE) ?: false, rootReady == true) { set(SharedPrefsKeys.TV_ROOT_DOWNGRADE, !(prefs?.get(SharedPrefsKeys.TV_ROOT_DOWNGRADE) ?: false)) } }
        item { OptionRow(if (compact) "授予所有请求的权限" else "Grant all requested permissions", prefs?.get(SharedPrefsKeys.TV_ROOT_GRANT) ?: false, rootReady == true) { set(SharedPrefsKeys.TV_ROOT_GRANT, !(prefs?.get(SharedPrefsKeys.TV_ROOT_GRANT) ?: false)) } }
        item { OptionRow(if (compact) "允许测试包" else "Allow test APKs", prefs?.get(SharedPrefsKeys.TV_ROOT_TEST) ?: false, rootReady == true) { set(SharedPrefsKeys.TV_ROOT_TEST, !(prefs?.get(SharedPrefsKeys.TV_ROOT_TEST) ?: false)) } }
        item { OptionRow(if (compact) "为所有用户安装" else "Install for all users", prefs?.get(SharedPrefsKeys.TV_ROOT_ALL_USERS) ?: false, rootReady == true) { set(SharedPrefsKeys.TV_ROOT_ALL_USERS, !(prefs?.get(SharedPrefsKeys.TV_ROOT_ALL_USERS) ?: false)) } }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OptionRow(label: String, checked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val compact = app.pwhs.tv.LocalTvCompactLayout.current
    if (compact) {
        val surface = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)
        TouchBox(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(11.dp),
            backgroundColor = surface,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 12.sp, lineHeight = 15.sp),
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .45f)
                )
                TouchSwitch(checked = checked, onCheckedChange = { if (enabled) onClick() }, enabled = enabled, compact = true)
            }
        }
        return
    }
    val surface = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)
    val colors = ClickableSurfaceDefaults.colors(
            containerColor = surface,
            focusedContainerColor = surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            focusedContentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = surface.copy(alpha = .22f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .42f),
        )
    val content: @Composable () -> Unit = {
        val compact = app.pwhs.tv.LocalTvCompactLayout.current
        Row(
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = if (compact) 14.dp else 24.dp,
                vertical = if (compact) 10.dp else 16.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                modifier = Modifier.weight(1f),
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .45f)
            )
            TouchSwitch(checked = checked, enabled = enabled, onCheckedChange = { if (enabled) onClick() }, compact = false)
        }
    }
    if (enabled) {
        Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f), colors = colors) { content() }
    } else {
        Surface(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))) { content() }
    }
}
