package com.jameslovallo.updates.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jameslovallo.updates.data.RepoSearchResult

/**
 * Content below the search bar. A typed "owner/name" (or GitHub URL) shows a direct-add row; any other text
 * searches GitHub repositories. Tapping a row adds it and installs the latest APK.
 */
@Composable
fun SearchPanel(
    query: String,
    directRepo: String?,
    results: List<RepoSearchResult>,
    loading: Boolean,
    error: String?,
    addedRepos: Set<String>,
    onAdd: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (directRepo != null) {
            item(key = "direct") {
                RepoRow(
                    title = directRepo,
                    subtitle = "Add this GitHub repo",
                    added = directRepo.lowercase() in addedRepos,
                    highlightAdd = true,
                    onClick = { onAdd(directRepo) },
                )
            }
        }
        if (query.isBlank()) {
            item(key = "hint") {
                HintText("Type a repo as owner/name, or search GitHub by app name.")
            }
        } else if (directRepo == null) {
            if (loading) {
                item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
            if (error != null) {
                item(key = "error") {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(items = results, key = { it.fullName }) { result ->
                RepoRow(
                    title = result.fullName,
                    subtitle = result.description,
                    added = result.fullName.lowercase() in addedRepos,
                    onClick = { onAdd(result.fullName) },
                )
            }
            if (!loading && error == null && results.isEmpty()) {
                item(key = "empty") {
                    HintText("No repositories with an APK found. Type owner/name to add one directly.")
                }
            }
        }
    }
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun RepoRow(
    title: String,
    subtitle: String?,
    added: Boolean,
    onClick: () -> Unit,
    highlightAdd: Boolean = false,
) {
    Card(
        onClick = onClick,
        enabled = !added,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            when {
                added -> Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Already added",
                    tint = MaterialTheme.colorScheme.primary,
                )

                else -> Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Add repo and install",
                    tint = if (highlightAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
