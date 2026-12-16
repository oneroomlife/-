package com.azurlane.blyy.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import com.azurlane.blyy.ui.components.BlyyFormDialog
import com.azurlane.blyy.ui.theme.AppSpacing
import com.azurlane.blyy.ui.theme.AppTypography
import com.azurlane.blyy.viewmodel.ArchiveType

/** 设置页「档案切换按钮」行的摘要文案：按顶栏实际顺序列出保留项 */
internal fun archiveSwitcherSummary(tabs: Set<ArchiveType>): String {
    val retained = ArchiveType.switcherOrder.filter { it in tabs }
    return if (retained.isEmpty()) {
        "全部隐藏，点击选择"
    } else {
        "保留：${retained.joinToString("、") { it.switcherLabel }}"
    }
}

/**
 * 档案切换按钮选择弹窗。
 *
 * 三个档案按钮可独立开关；每次切换立即经 ViewModel 写入 DataStore，
 * 顶栏无需重启即可同步，全部关闭时自动隐藏整个切换器。
 */
@Composable
internal fun ArchiveSwitcherSettingsDialog(
    visibleTabs: Set<ArchiveType>,
    onToggle: (ArchiveType, Boolean) -> Unit,
    onShowAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val allSelected = ArchiveType.switcherOrder.all { it in visibleTabs }

    BlyyFormDialog(
        onDismiss = onDismiss,
        title = "档案切换按钮",
        icon = {
            Icon(
                imageVector = Icons.Rounded.SwapHoriz,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.Sm)
            ) {
                Text(
                    text = "选择要保留在船坞顶栏的切换按钮，选择会立即生效。全部关闭后，顶栏会隐藏切换器。",
                    style = AppTypography.BodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(AppSpacing.Xxs))
                ArchiveType.switcherOrder.forEach { type ->
                    ArchiveTabToggleRow(
                        type = type,
                        checked = type in visibleTabs,
                        onCheckedChange = { checked -> onToggle(type, checked) }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "完成",
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onShowAll, enabled = !allSelected) {
                Text(text = "全部显示")
            }
        }
    )
}

@Composable
private fun ArchiveTabToggleRow(
    type: ArchiveType,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val shape = RoundedCornerShape(AppSpacing.Corner.Md)
    val rowBackground = if (checked) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(rowBackground)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = AppSpacing.Md, vertical = AppSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = type.galleryTitle,
                style = AppTypography.TitleSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(AppSpacing.Xxs))
            Text(
                text = "顶栏按钮「${type.switcherLabel}」",
                style = AppTypography.BodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(AppSpacing.Sm))
        Switch(
            checked = checked,
            // 整行已由 toggleable 处理点击语义，开关仅负责显示，避免重复回调和双焦点
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                checkedThumbColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}
