package com.wbackup.webdav.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.FolderRunStatus
import com.wbackup.webdav.ui.theme.StatusColors

/** 状态标签的配色 */
data class ChipStyle(val text: String, val fg: Color, val bg: Color)

@Composable
fun resultStatusStyle(status: BackupResultStatus): ChipStyle {
    val dark = isSystemInDarkTheme()
    return when (status) {
        BackupResultStatus.SUCCESS -> ChipStyle(
            "成功",
            if (dark) StatusColors.successDark else StatusColors.success,
            if (dark) StatusColors.successContainerDark else StatusColors.successContainer
        )

        BackupResultStatus.PARTIAL -> ChipStyle(
            "部分成功",
            if (dark) StatusColors.warningDark else StatusColors.warning,
            if (dark) StatusColors.warningContainerDark else StatusColors.warningContainer
        )

        BackupResultStatus.FAILED -> ChipStyle(
            "失败",
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer
        )

        BackupResultStatus.CANCELLED -> ChipStyle(
            "已取消",
            if (dark) StatusColors.neutralDark else StatusColors.neutral,
            if (dark) StatusColors.neutralContainerDark else StatusColors.neutralContainer
        )

        BackupResultStatus.NEVER -> ChipStyle(
            "未备份",
            if (dark) StatusColors.neutralDark else StatusColors.neutral,
            if (dark) StatusColors.neutralContainerDark else StatusColors.neutralContainer
        )
    }
}

@Composable
fun folderRunStatusStyle(status: FolderRunStatus): ChipStyle {
    val dark = isSystemInDarkTheme()
    return when (status) {
        FolderRunStatus.WAITING -> ChipStyle(
            "等待中",
            if (dark) StatusColors.neutralDark else StatusColors.neutral,
            if (dark) StatusColors.neutralContainerDark else StatusColors.neutralContainer
        )

        FolderRunStatus.SCANNING -> ChipStyle(
            "扫描中",
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primaryContainer
        )

        FolderRunStatus.UPLOADING -> ChipStyle(
            "上传中",
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primaryContainer
        )

        FolderRunStatus.COMPLETED -> ChipStyle(
            "已完成",
            if (dark) StatusColors.successDark else StatusColors.success,
            if (dark) StatusColors.successContainerDark else StatusColors.successContainer
        )

        FolderRunStatus.FAILED -> ChipStyle(
            "失败",
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer
        )

        FolderRunStatus.CANCELLED -> ChipStyle(
            "已取消",
            if (dark) StatusColors.neutralDark else StatusColors.neutral,
            if (dark) StatusColors.neutralContainerDark else StatusColors.neutralContainer
        )
    }
}

@Composable
fun StatusChip(style: ChipStyle, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(style.bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = style.text,
            style = MaterialTheme.typography.labelSmall,
            color = style.fg
        )
    }
}

/** 表单区块标题 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

/** 带说明文字的开关行 */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** 空状态占位 */
@Composable
fun EmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.Inbox,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            action()
        }
    }
}

/** 键值对信息行 */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = valueColor ?: MaterialTheme.colorScheme.onSurface
        )
    }
}
