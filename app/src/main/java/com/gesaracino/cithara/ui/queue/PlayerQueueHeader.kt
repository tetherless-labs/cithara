package com.gesaracino.cithara.ui.queue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gesaracino.cithara.R

@Composable
fun PlayerQueueHeader(
    songCount: Int,
    totalDurationSeconds: Long,
    upcomingSongsCount: Int,
    isSyncEnabled: Boolean,
    onClearUpcoming: () -> Unit,
    onShuffleUpcoming: () -> Unit,
    onSaveToPlaylist: () -> Unit,
    onDownloadAll: () -> Unit,
    onLoadSavedQueue: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val (hours, minutes, seconds) = remember(totalDurationSeconds) {
        Triple(
            totalDurationSeconds / 3600,
            (totalDurationSeconds % 3600) / 60,
            totalDurationSeconds % 60
        )
    }
    val countText = pluralStringResource(R.plurals.player_queue_song_count, songCount, songCount)
    val durationText = when {
        hours > 0 && minutes > 0 -> "${pluralStringResource(R.plurals.player_queue_duration_hours, hours.toInt(), hours.toInt())} ${pluralStringResource(R.plurals.player_queue_duration_minutes, minutes.toInt(), minutes.toInt())}"
        hours > 0 -> pluralStringResource(R.plurals.player_queue_duration_hours, hours.toInt(), hours.toInt())
        minutes > 0 -> pluralStringResource(R.plurals.player_queue_duration_minutes, minutes.toInt(), minutes.toInt())
        else -> pluralStringResource(R.plurals.player_queue_duration_seconds, seconds.toInt(), seconds.toInt())
    }
    val subtitle = if (songCount > 0) {
        "$countText • $durationText"
    } else {
        stringResource(R.string.player_queue_empty)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Title and Subtitle Column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = stringResource(R.string.player_queue_up_next),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Actions: [Shuffle upcoming] [Clear] [⋮ More], each at least 48dp tall
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onShuffleUpcoming,
                    enabled = upcomingSongsCount > 1,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_shuffle),
                        contentDescription = stringResource(R.string.player_queue_shuffle_upcoming)
                    )
                }

                TextButton(
                    onClick = onClearUpcoming,
                    enabled = upcomingSongsCount > 0,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(text = stringResource(R.string.player_queue_clear_short))
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_more_vert),
                            contentDescription = stringResource(R.string.content_description_more_options),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.player_queue_save_to_playlist)) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_playlist_add),
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onSaveToPlaylist()
                            },
                            enabled = songCount > 0
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.player_queue_download_all)) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_download),
                                    contentDescription = null
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDownloadAll()
                            },
                            enabled = songCount > 0
                        )
                        if (isSyncEnabled) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.player_queue_load_queue)) },
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_bookmark_sync),
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onLoadSavedQueue()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
