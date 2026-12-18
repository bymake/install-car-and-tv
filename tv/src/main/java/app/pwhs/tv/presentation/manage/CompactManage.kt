package app.pwhs.tv.presentation.manage

import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.pwhs.core.domain.InstalledApp
import app.pwhs.tv.R
import app.pwhs.tv.formatSize
import app.pwhs.tv.rememberAppIcon
import app.pwhs.tv.ui.components.CompactPageHeader
import app.pwhs.tv.ui.components.TouchBox

/**
 * Phone / portrait Manage tab: compact dense layout (small header, one-line
 * chips, two-line app rows) plus a low bottom sheet for the selected app.
 * The TV landscape ManageScreen keeps using its original panes.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun CompactManagePane(
    uiState: ManageUiState,
    selected: InstalledApp?,
    firstRowFocus: FocusRequester,
    onSelect: (InstalledApp) -> Unit,
    onSearch: (String) -> Unit,
    onFilter: (AppFilter) -> Unit,
    onSort: (SortBy) -> Unit,
    onOpen: (InstalledApp) -> Unit,
    onForceStop: (InstalledApp) -> Unit,
    onToggleEnabled: (InstalledApp) -> Unit,
    onClearData: (InstalledApp) -> Unit,
    onUninstall: (InstalledApp) -> Unit,
    onExtract: (InstalledApp) -> Unit,
    onAppSettings: (InstalledApp) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstPackage = uiState.filteredApps.firstOrNull()?.packageName
    val rootInteraction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(
                interactionSource = rootInteraction,
                indication = null,
                onClick = onDismiss,
            )
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp)) {
            CompactPageHeader(title = stringResource(R.string.tv_nav_manage))
            Spacer(Modifier.height(2.dp))
            val searchShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(searchShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                    .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f), searchShape)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (uiState.searchQuery.isEmpty()) {
                        Text(
                            text = stringResource(R.string.tv_manage_search_placeholder),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 15.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearch,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SmallChip(stringResource(R.string.tv_manage_filter_user), uiState.filter == AppFilter.User) { onFilter(AppFilter.User) }
                SmallChip(stringResource(R.string.tv_manage_filter_system), uiState.filter == AppFilter.System) { onFilter(AppFilter.System) }
                SmallChip(stringResource(R.string.tv_manage_filter_disabled), uiState.filter == AppFilter.Disabled) { onFilter(AppFilter.Disabled) }
                SmallChip(stringResource(R.string.tv_manage_sort_name), uiState.sortBy == SortBy.Name) { onSort(SortBy.Name) }
                SmallChip(stringResource(R.string.tv_manage_sort_size), uiState.sortBy == SortBy.Size) { onSort(SortBy.Size) }
                SmallChip(stringResource(R.string.tv_manage_sort_date), uiState.sortBy == SortBy.Date) { onSort(SortBy.Date) }
            }
            Spacer(Modifier.height(6.dp))
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onFocusChanged { if (!it.hasFocus && selected != null) onDismiss() },
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (uiState.isLoading) {
                items(6) { CompactLoadingRow() }
            } else if (uiState.filteredApps.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Rounded.SearchOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.tv_manage_empty),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (uiState.searchQuery.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            SmallChip(stringResource(R.string.tv_manage_clear_search), false) { onSearch("") }
                        }
                    }
                }
            } else {
                items(uiState.filteredApps, key = { it.packageName }) { app ->
                    CompactAppRow(
                        app = app,
                        selected = selected?.packageName == app.packageName,
                        focusRequester = if (app.packageName == firstPackage) firstRowFocus else null,
                        onClick = { onSelect(app) },
                    )
                }
            }
        }

        // Keep the last selected app while the exit animation plays, so the sheet can slide away
        // instead of vanishing in one frame.
        var lastSheetApp by remember { mutableStateOf<InstalledApp?>(null) }
        SideEffect { if (selected != null) lastSheetApp = selected }
        val sheetApp = selected ?: lastSheetApp
        AnimatedVisibility(
            visible = selected != null && !uiState.isLoading,
            enter = expandVertically(animationSpec = tween(220), expandFrom = Alignment.Bottom) +
                fadeIn(animationSpec = tween(180)),
            exit = shrinkVertically(animationSpec = tween(180), shrinkTowards = Alignment.Bottom) +
                fadeOut(animationSpec = tween(120)),
        ) {
            if (sheetApp != null) {
                CompactDetailSheet(
                    app = sheetApp,
                    rootAvailable = uiState.rootAvailable,
                    onOpen = { onOpen(sheetApp) },
                    onForceStop = { onForceStop(sheetApp) },
                    onToggleEnabled = { onToggleEnabled(sheetApp) },
                    onClearData = { onClearData(sheetApp) },
                    onUninstall = { onUninstall(sheetApp) },
                    onExtract = { onExtract(sheetApp) },
                    onAppSettings = { onAppSettings(sheetApp) },
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SmallChip(label: String, selected: Boolean, onClick: () -> Unit) {
    TouchBox(
        onClick = onClick,
        modifier = Modifier.height(24.dp),
        shape = RoundedCornerShape(12.dp),
        backgroundColor = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CompactAppRow(
    app: InstalledApp,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val icon = rememberAppIcon(app.packageName, sizePx = 78)
    TouchBox(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { if (it.isFocused && !selected) onClick() },
        shape = RoundedCornerShape(11.dp),
        backgroundColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    Image(bitmap = icon, contentDescription = null, modifier = Modifier.fillMaxSize().padding(2.dp))
                } else {
                    Text(
                        text = app.appName.take(1).uppercase(),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = app.appName,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.sp, lineHeight = 16.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "v${app.versionName}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                        maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatSize(context, app.sizeBytes),
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp, lineHeight = 13.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(1.dp))
                Icon(
                    imageVector = if (selected) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun CompactLoadingRow() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShimmerBox(modifier = Modifier.size(34.dp), shape = RoundedCornerShape(7.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            ShimmerBox(modifier = Modifier.width(100.dp).height(10.dp), shape = RoundedCornerShape(4.dp))
            Spacer(Modifier.height(5.dp))
            ShimmerBox(modifier = Modifier.width(140.dp).height(8.dp), shape = RoundedCornerShape(4.dp))
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CompactDetailSheet(
    app: InstalledApp,
    rootAvailable: Boolean,
    onOpen: () -> Unit,
    onForceStop: () -> Unit,
    onToggleEnabled: () -> Unit,
    onClearData: () -> Unit,
    onUninstall: () -> Unit,
    onExtract: () -> Unit,
    onAppSettings: () -> Unit,
) {
    val icon = rememberAppIcon(app.packageName, sizePx = 108)
    val sheetShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(sheetShape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f), sheetShape)
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    Image(bitmap = icon, contentDescription = null, modifier = Modifier.fillMaxSize().padding(2.dp))
                } else {
                    Text(app.appName.take(1).uppercase(), style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp))
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = app.appName,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, lineHeight = 17.sp),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "v${app.versionName}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 13.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        val actionShape = RoundedCornerShape(9.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            SheetButton(stringResource(R.string.tv_manage_action_uninstall), destructive = true, onClick = onUninstall, shape = actionShape, modifier = Modifier.weight(1f))
            if (rootAvailable) {
                SheetButton(
                    stringResource(if (app.enabled) R.string.tv_manage_action_disable else R.string.tv_manage_action_enable),
                    onClick = onToggleEnabled,
                    shape = actionShape,
                    modifier = Modifier.weight(1f),
                )
                SheetButton(stringResource(R.string.tv_manage_action_clear_data), onClick = onClearData, shape = actionShape, modifier = Modifier.weight(1f))
            }
            SheetButton(stringResource(R.string.tv_manage_action_extract), onClick = onExtract, shape = actionShape, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(1.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            SheetLink("打开", onClick = onOpen, modifier = Modifier.weight(1f))
            if (rootAvailable) {
                SheetLink("强停", onClick = onForceStop, modifier = Modifier.weight(1f))
            }
            SheetLink("设置", onClick = onAppSettings, modifier = Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StorageRow(sizeBytes: Long) {
    val context = LocalContext.current
    val totalBytes = remember {
        runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.blockCountLong * stat.blockSizeLong
        }.getOrDefault(0L)
    }
    val fraction = if (totalBytes > 0) (sizeBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.tv_manage_storage_used),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatSize(context, sizeBytes),
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp, lineHeight = 16.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Column(modifier = Modifier.weight(1.2f)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceAtLeast(if (sizeBytes > 0) 0.05f else 0f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${formatSize(context, sizeBytes)} / ${formatSize(context, totalBytes)}",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 8.5.sp, lineHeight = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SheetButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    shape: Shape = RoundedCornerShape(9.dp),
) {
    TouchBox(
        onClick = onClick,
        modifier = modifier.height(32.dp),
        shape = shape,
        backgroundColor = if (destructive) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        else MaterialTheme.colorScheme.surface,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp, lineHeight = 13.sp),
            fontWeight = FontWeight.SemiBold,
            color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SheetLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TouchBox(
        onClick = onClick,
        modifier = modifier.height(24.dp),
        shape = RoundedCornerShape(7.dp),
        backgroundColor = Color.Transparent,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 10.5.sp, lineHeight = 13.sp),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}