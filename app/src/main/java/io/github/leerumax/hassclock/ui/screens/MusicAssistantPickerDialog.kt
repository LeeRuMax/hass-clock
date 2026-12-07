package io.github.leerumax.hassclock.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.MusicAssistantClient
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.MediaCatalogItem
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.components.HaSegmentedRow
import io.github.leerumax.hassclock.ui.components.SegmentOption
import io.github.leerumax.hassclock.ui.theme.HaBlue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MusicAssistantPickerDialog(
    state: ClockState,
    currentUri: String,
    currentTitle: String,
    onSelect: (title: String, uri: String, mediaType: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableIntStateOf(0) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchLibraryOnly by remember { mutableStateOf(false) }
    var customUri by remember { mutableStateOf(currentUri) }
    var customTitle by remember { mutableStateOf(currentTitle) }
    var items by remember { mutableStateOf(state.haCache.cachedMaPlaylists) }
    var loading by remember { mutableStateOf(false) }

    val haCfg = state.haConfig
    val entryId = state.haCache.musicAssistantEntryId
    val maReady = haCfg.isConfigured && entryId.isNotBlank()

    fun loadTab(tab: Int, favOnly: Boolean) {
        if (!maReady) return
        if (tab == 6) {
            val q = searchQuery.trim()
            if (q.isEmpty()) return
            loading = true
            scope.launch {
                val found = withContext(Dispatchers.IO) {
                    MusicAssistantClient.search(haCfg, entryId, q, libraryOnly = searchLibraryOnly, limit = 15)
                }
                items = found
                loading = false
            }
            return
        }

        val mType = when (tab) {
            0 -> "playlist"
            1 -> "radio"
            2 -> "album"
            3 -> "track"
            4 -> "artist"
            else -> "podcast"
        }
        if (!favOnly) {
            when (tab) {
                0 -> if (state.haCache.cachedMaPlaylists.isNotEmpty()) items = state.haCache.cachedMaPlaylists
                1 -> if (state.haCache.cachedMaRadio.isNotEmpty()) items = state.haCache.cachedMaRadio
            }
        }
        loading = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                MusicAssistantClient.getLibrary(
                    config = haCfg,
                    entryId = entryId,
                    mediaType = mType,
                    favoritesOnly = favOnly,
                    orderBy = if (favOnly) "name" else "last_played_desc",
                    limit = 50,
                )
            }
            if (!favOnly) {
                when (tab) {
                    0 -> if (loaded.isNotEmpty()) store.updateMaCache(playlists = loaded)
                    1 -> if (loaded.isNotEmpty()) store.updateMaCache(radio = loaded)
                }
            }
            items = loaded
            loading = false
        }
    }

    LaunchedEffect(maReady, activeTab, favoritesOnly) {
        if (maReady && activeTab != 6) loadTab(activeTab, favoritesOnly)
        else if (activeTab == 6 && searchQuery.isBlank()) items = emptyList()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.MusicNote, contentDescription = null, tint = HaBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Music Assistant")
            }
        },
        text = {
            Column(modifier = Modifier.heightIn(max = 480.dp)) {
                if (maReady) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    ) {
                        listOf(
                            stringResource(R.string.picker_playlists),
                            stringResource(R.string.picker_radio),
                            stringResource(R.string.picker_albums),
                            stringResource(R.string.picker_tracks),
                            stringResource(R.string.picker_artists),
                            stringResource(R.string.picker_podcasts),
                            stringResource(R.string.common_search),
                        ).forEachIndexed { idx, lbl ->
                            FilterChip(selected = activeTab == idx, onClick = { activeTab = idx }, label = { Text(lbl, maxLines = 1) })
                        }
                    }

                    if (activeTab in 0..5) {
                        Spacer(Modifier.height(6.dp))
                        HaSegmentedRow(
                            options = listOf(
                                SegmentOption(false, stringResource(R.string.picker_recent)),
                                SegmentOption(true, stringResource(R.string.picker_favorites)),
                            ),
                            selected = favoritesOnly,
                            onSelect = { favoritesOnly = it },
                        )
                    } else {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text(stringResource(R.string.common_search_hint)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = { loadTab(6, false) }) { Text(stringResource(R.string.common_go)) }
                        }
                        Spacer(Modifier.height(6.dp))
                        HaSegmentedRow(
                            options = listOf(
                                SegmentOption(false, stringResource(R.string.picker_all_services)),
                                SegmentOption(true, stringResource(R.string.picker_library)),
                            ),
                            selected = searchLibraryOnly,
                            onSelect = {
                                searchLibraryOnly = it
                                if (searchQuery.isNotBlank()) loadTab(6, false)
                            },
                        )
                    }

                    if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))

                    Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        items.take(50).forEach { item ->
                            MaCatalogRow(item) { onSelect(item.title, item.uri, item.mediaType) }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline)
                        PasteMaUriBox(customUri, { customUri = it }, customTitle, { customTitle = it })
                    }
                } else {
                    PasteMaUriBox(customUri, { customUri = it }, customTitle, { customTitle = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = customUri.trim()
                    if (trimmed.isNotBlank()) {
                        val maId = ClockMath.toMusicAssistantMediaId(trimmed)
                        val inferredType = ClockMath.inferMusicAssistantMediaType(maId, "playlist")
                        onSelect(customTitle.ifBlank { trimmed }, maId, inferredType)
                    } else onDismiss()
                },
            ) {
                Text(stringResource(R.string.common_use))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun MaCatalogRow(item: MediaCatalogItem, onClick: () -> Unit) {
    val icon = when (item.mediaType) {
        "radio" -> HaIcons.Radio
        "album" -> HaIcons.Album
        "artist" -> HaIcons.Person
        "podcast", "audiobook" -> HaIcons.Podcast
        else -> HaIcons.MusicNote
    }
    val tint = if (item.mediaType == "radio") HaBlue else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(vertical = 8.dp, horizontal = 6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) {
                Text(
                    item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.mediaType == "radio") HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PasteMaUriBox(
    uri: String,
    onUriChange: (String) -> Unit,
    title: String,
    onTitleChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = uri,
        onValueChange = onUriChange,
        label = { Text("URI / URL") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(
        value = title,
        onValueChange = onTitleChange,
        label = { Text(stringResource(R.string.common_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}
