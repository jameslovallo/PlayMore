package com.jameslovallo.updates.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jameslovallo.updates.R
import com.jameslovallo.updates.data.UpdateStage
import com.jameslovallo.updates.ui.AppTileUi
import com.jameslovallo.updates.ui.theme.UpdatesTheme

/** One grid card: icon, name and author on top, one action button below. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppTile(
    tile: AppTileUi,
    onClick: () -> Unit,
    onIconClick: () -> Unit,
    onOpenAction: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = MaterialTheme.shapes.largeIncreased
    // The system installer asks for confirmation, so the tile keeps showing the running state and does not wait.
    val actionRunning = tile.buildInProgress ||
        tile.stage == UpdateStage.CHECKING ||
        tile.stage == UpdateStage.DOWNLOADING ||
        tile.stage == UpdateStage.INSTALLING ||
        tile.stage == UpdateStage.AWAITING_CONFIRMATION
    // Download and install show progress but take no taps, so the same app cannot start twice.
    val installInProgress = tile.stage == UpdateStage.DOWNLOADING ||
        tile.stage == UpdateStage.INSTALLING ||
        tile.stage == UpdateStage.AWAITING_CONFIRMATION
    val actionFailed = !actionRunning && (tile.error != null || tile.buildFailed)
    val status = when {
        tile.stage == UpdateStage.DOWNLOADING -> TileStatus.Downloading
        tile.stage == UpdateStage.INSTALLING ||
            tile.stage == UpdateStage.AWAITING_CONFIRMATION -> TileStatus.Installing
        tile.buildInProgress || tile.stage == UpdateStage.CHECKING -> TileStatus.ActionRunning
        tile.installed && !tile.updateAvailable && tile.error == null && !tile.buildFailed ->
            TileStatus.UpToDate
        else -> null
    }
    val buttonLabel = when {
        tile.buildInProgress -> "Action running"
        tile.stage == UpdateStage.DOWNLOADING -> "Downloading"
        tile.stage == UpdateStage.INSTALLING || tile.stage == UpdateStage.AWAITING_CONFIRMATION -> "Installing"
        tile.stage == UpdateStage.CHECKING -> "Checking"
        actionFailed -> "Action failed"
        !tile.installed -> "Install"
        tile.updateAvailable -> "Update"
        else -> "Check for updates"
    }
    Surface(
        modifier = modifier
            .clip(shape)
            .combinedClickable(
                enabled = !installInProgress,
                onClick = onClick,
                onLongClick = onLongClick,
                onClickLabel = buttonLabel,
                onLongClickLabel = "Remove app",
            ),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(tile, onClick = if (tile.installed && !installInProgress) onIconClick else null)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tile.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tile.author,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (tile.error != null || tile.buildFailed) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = tile.error?.let { "Error: $it" } ?: "Action failed",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            AppTileButton(
                label = buttonLabel,
                status = status,
                onClick = if (actionRunning || actionFailed) onOpenAction else onClick,
                error = actionFailed,
                filled = tile.installed && tile.updateAvailable && !actionRunning && !actionFailed,
                enabled = !installInProgress,
            )
        }
    }
}

private enum class TileStatus { UpToDate, ActionRunning, Downloading, Installing }

@Composable
private fun AppTileStatusIcon(status: TileStatus) {
    val tint = LocalContentColor.current
    val modifier = Modifier.size(18.dp)
    when (status) {
        TileStatus.UpToDate -> Icon(
            imageVector = Icons.Rounded.ThumbUp,
            contentDescription = "Up to date",
            tint = tint,
            modifier = modifier,
        )

        TileStatus.ActionRunning -> Icon(
            painter = painterResource(R.drawable.ic_github),
            contentDescription = "Action running",
            tint = tint,
            modifier = modifier,
        )

        TileStatus.Downloading -> {
            val transition = rememberInfiniteTransition(label = "download")
            val offsetY by transition.animateFloat(
                initialValue = -2.5f,
                targetValue = 2.5f,
                animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
                label = "downloadOffset",
            )
            Icon(
                painter = painterResource(R.drawable.ic_download),
                contentDescription = "Downloading",
                tint = tint,
                modifier = modifier.graphicsLayer { translationY = offsetY.dp.toPx() },
            )
        }

        TileStatus.Installing -> {
            val transition = rememberInfiniteTransition(label = "install")
            val angle by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
                label = "gearRotation",
            )
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "Installing",
                tint = tint,
                modifier = modifier.rotate(angle),
            )
        }
    }
}

@Composable
private fun AppTileButton(
    label: String,
    status: TileStatus?,
    onClick: () -> Unit,
    error: Boolean,
    filled: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val content: @Composable RowScope.() -> Unit = {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status != null) {
                AppTileStatusIcon(status)
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
            )
        }
    }
    val footerModifier = modifier.fillMaxWidth().height(48.dp)
    val contentPadding = PaddingValues(0.dp)
    if (filled) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = footerModifier,
            shape = RectangleShape,
            contentPadding = contentPadding,
            content = content,
        )
    } else {
        TextButton(
            onClick = onClick,
            enabled = enabled,
            modifier = footerModifier,
            shape = RectangleShape,
            contentPadding = contentPadding,
            colors = ButtonDefaults.textButtonColors(
                contentColor = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            ),
            content = content,
        )
    }
}

@Composable
private fun AppIcon(tile: AppTileUi, onClick: (() -> Unit)?) {
    val iconShape = MaterialTheme.shapes.medium
    val clickModifier = if (onClick != null) {
        Modifier.clip(iconShape).clickable(onClickLabel = "Open app", onClick = onClick)
    } else {
        Modifier
    }
    Box(
        modifier = Modifier.size(48.dp).then(clickModifier),
        contentAlignment = Alignment.Center,
    ) {
        val icon = tile.icon
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp).clip(iconShape),
                contentScale = ContentScale.Crop,
            )
        } else {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = iconShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = tile.name.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "No apps yet",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Tap the plus icon and enter a GitHub repo like owner/app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview(showBackground = true, widthDp = 480, heightDp = 160)
@Composable
private fun AppTilePreview() {
    UpdatesTheme {
        Row(modifier = Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppTile(
                tile = AppTileUi(
                    repo = "owner/app",
                    name = "Example App",
                    version = "2.4.1",
                    nextVersion = "2.5.0",
                    installed = true,
                    updateAvailable = true,
                ),
                onClick = {},
                onIconClick = {},
                onOpenAction = {},
                onLongClick = {},
                modifier = Modifier.weight(1f),
            )
            AppTile(
                tile = AppTileUi(
                    repo = "owner/other",
                    name = "Running App",
                    version = "1.0.0",
                    buildInProgress = true,
                    buildStartedAtMillis = 0L,
                    previousBuildDurationMillis = 1000L,
                ),
                onClick = {},
                onIconClick = {},
                onOpenAction = {},
                onLongClick = {},
                modifier = Modifier.weight(1f),
            )
            AppTile(
                tile = AppTileUi(
                    repo = "owner/fresh",
                    name = "Fresh App",
                    version = "",
                    nextVersion = "1.0.0",
                    installed = false,
                    updateAvailable = true,
                ),
                onClick = {},
                onIconClick = {},
                onOpenAction = {},
                onLongClick = {},
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 320, heightDp = 360)
@Composable
private fun EmptyStatePreview() {
    UpdatesTheme {
        EmptyState()
    }
}
