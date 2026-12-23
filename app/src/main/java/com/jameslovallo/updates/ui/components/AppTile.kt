package com.jameslovallo.updates.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.jameslovallo.updates.R
import com.jameslovallo.updates.data.UpdateStage
import com.jameslovallo.updates.ui.AppTileUi
import com.jameslovallo.updates.ui.theme.UpdatesTheme
import kotlinx.coroutines.delay

/** One grid card: icon, name and author on top, version row with update arrow or action progress below. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppTile(
    tile: AppTileUi,
    onClick: () -> Unit,
    onIconClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = MaterialTheme.shapes.largeIncreased
    // The system installer asks for confirmation, so the tile keeps showing the ring and does not wait.
    val actionRunning = tile.buildInProgress ||
        tile.stage == UpdateStage.CHECKING ||
        tile.stage == UpdateStage.DOWNLOADING ||
        tile.stage == UpdateStage.INSTALLING ||
        tile.stage == UpdateStage.AWAITING_CONFIRMATION
    // Only an installed app can upgrade, so only it gets the version arrow. Progress replaces the arrow.
    val showArrow = tile.installed && !actionRunning && tile.updateAvailable
    Surface(
        modifier = modifier
            .height(116.dp)
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onClickLabel = when {
                    !tile.installed -> "Install app"
                    tile.updateAvailable -> "Update app"
                    else -> "Check for updates"
                },
                onLongClickLabel = "Remove app",
            ),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(tile, onClick = if (tile.installed) onIconClick else null)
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
                if (tile.error != null) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "Error: ${tile.error}",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            // Bottom-aligned so the version text keeps its place when the taller progress ring shows on the right.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                if (tile.installed) {
                    Text(
                        text = tile.version,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (showArrow) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                when {
                    actionRunning -> ActionProgress(
                        startedAtMillis = tile.buildStartedAtMillis,
                        previousDurationMillis = tile.previousBuildDurationMillis,
                        building = tile.buildInProgress,
                        downloading = tile.stage == UpdateStage.DOWNLOADING,
                        installing = tile.stage == UpdateStage.INSTALLING,
                    )

                    !tile.installed -> InstallButton(onClick = onClick)

                    tile.updateAvailable && tile.nextVersion != null -> Text(
                        text = tile.nextVersion,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    tile.updateAvailable -> Text(
                        text = "Update",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Fraction of the current action time over the previous action time, or null when there is no prior time. */
internal fun actionProgressFraction(nowMillis: Long, startedAtMillis: Long?, previousDurationMillis: Long?): Float? {
    if (startedAtMillis == null || previousDurationMillis == null || previousDurationMillis <= 0L) return null
    return ((nowMillis - startedAtMillis).toFloat() / previousDurationMillis.toFloat()).coerceIn(0f, 1f)
}

@Composable
private fun ActionProgress(
    startedAtMillis: Long?,
    previousDurationMillis: Long?,
    building: Boolean,
    downloading: Boolean,
    installing: Boolean,
) {
    val progress by produceState<Float?>(
        initialValue = actionProgressFraction(System.currentTimeMillis(), startedAtMillis, previousDurationMillis),
        key1 = startedAtMillis,
        key2 = previousDurationMillis,
    ) {
        val start = startedAtMillis
        val previous = previousDurationMillis
        if (start == null || previous == null || previous <= 0L) {
            value = null
            return@produceState
        }
        while (true) {
            value = actionProgressFraction(System.currentTimeMillis(), start, previous)
            delay(100L)
        }
    }
    val fraction = progress
    val label = when {
        installing -> "Installing"
        building -> "Building"
        downloading -> "Downloading"
        else -> "Action running"
    }
    Box(
        modifier = Modifier.size(26.dp).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (fraction == null) {
            CircularProgressIndicator(
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 2.5.dp,
            )
        } else {
            CircularProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 2.5.dp,
            )
        }
        if (installing) {
            // The gear spins while the installer works, so install progress reads as active.
            val spin by rememberInfiniteTransition(label = "installSpin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "installSpinAngle",
            )
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp).rotate(spin),
            )
        } else {
            // GitHub work (checking, building, downloading, waiting on the system installer) shows the GitHub logo.
            Icon(
                painter = painterResource(R.drawable.ic_github),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun InstallButton(onClick: () -> Unit) {
    Text(
        text = "Install",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onPrimary,
        maxLines = 1,
        modifier = Modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClickLabel = "Install app", onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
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
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Surface(
                modifier = Modifier.fillMaxSize(),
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
