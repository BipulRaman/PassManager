package `in`.bipul.passman.ui.vault

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.SearchPill
import `in`.bipul.passman.ui.components.TabHeader
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.VaultState

/** Notes in one folder; [key] "" holds the notes without a folder. */
internal data class NoteFolder(val key: String, val name: String, val notes: List<Item>)

/** [notes] grouped by folder (folder names compared ignoring case), A–Z, with the notes without a folder last. */
internal fun noteFolders(notes: List<Item>): List<NoteFolder> =
    notes.groupBy { it.folder.trim().lowercase() }
        .map { (key, items) -> NoteFolder(key, items.first().folder.trim(), items) }
        .sortedWith(compareBy<NoteFolder> { it.key.isEmpty() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

private const val FAVORITES_KEY = "\u0000favorites"

/**
 * The Notes tab: secure notes grouped by folder. Each folder is a card that folds away; Expand all and
 * Collapse all switch between every note and an overview of the folders with their counts. Searching
 * looks through titles, text and fields and opens every folder with a match.
 */
@Composable
fun NotesTab(state: VaultState.Open) {
    val app = LocalAppState.current
    var query by rememberSaveable { mutableStateOf("") }
    val collapsed = rememberSaveable(
        saver = listSaver<SnapshotStateList<String>, String>(save = { it.toList() }, restore = { it.toMutableStateList() }),
    ) { mutableStateListOf() }
    val notes = remember(state.revision) { search(state.active, "", Filter.NOTES, "") }
    val results = remember(state.revision, query) { search(state.active, query, Filter.NOTES, "") }
    val searching = query.isNotBlank()
    val folders = remember(results) { noteFolders(results) }
    val favorites = remember(results, searching) { if (searching) emptyList() else results.filter { it.favorite } }
    val keys = remember(folders, favorites) { folders.map { it.key } + if (favorites.isNotEmpty()) listOf(FAVORITES_KEY) else emptyList() }
    val allCollapsed = keys.isNotEmpty() && keys.all { it in collapsed }
    fun toggle(key: String) {
        if (!collapsed.remove(key)) collapsed.add(key)
    }

    Column(Modifier.fillMaxSize()) {
        TabHeader(stringResource(R.string.tab_notes))
        if (notes.isEmpty()) {
            EmptyState(
                icon = R.drawable.ic_note,
                title = stringResource(R.string.empty_notes_title),
                text = stringResource(R.string.empty_notes_text),
            ) {
                FilledTonalButton(onClick = { app.nav.push(Screen.Edit(null, ItemType.NOTE)) }) { Text(stringResource(R.string.new_note)) }
            }
            return@Column
        }
        SearchPill(query, { query = it }, stringResource(R.string.search_notes))
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val folderCount = folders.count { it.key.isNotEmpty() }
            val summary = buildList {
                add(pluralStringResource(R.plurals.count_notes, results.size, results.size))
                if (folderCount > 0) add(pluralStringResource(R.plurals.count_folders, folderCount, folderCount))
            }.joinToString(" · ")
            Text(
                summary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
            )
            if (!searching && keys.size > 1) {
                TextButton(onClick = {
                    collapsed.clear()
                    if (!allCollapsed) collapsed.addAll(keys)
                }) {
                    PassIcon(if (allCollapsed) R.drawable.ic_unfold_more else R.drawable.ic_unfold_less, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (allCollapsed) R.string.expand_all else R.string.collapse_all))
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (results.isEmpty()) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.no_results),
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (favorites.isNotEmpty()) {
                item(key = FAVORITES_KEY) {
                    FolderCard(
                        title = stringResource(R.string.favorites),
                        icon = R.drawable.ic_star_filled,
                        iconTint = Depth.Star,
                        notes = favorites,
                        expanded = FAVORITES_KEY !in collapsed,
                        onToggle = { toggle(FAVORITES_KEY) },
                        onAdd = null,
                    )
                }
            }
            items(folders, key = { "folder/" + it.key }) { folder ->
                FolderCard(
                    title = folder.name.ifEmpty { stringResource(R.string.no_folder) },
                    icon = if (folder.key.isEmpty()) R.drawable.ic_note else R.drawable.ic_folder,
                    iconTint = MaterialTheme.colorScheme.primary,
                    notes = folder.notes,
                    expanded = searching || folder.key !in collapsed,
                    onToggle = if (searching) null else ({ toggle(folder.key) }),
                    onAdd = { app.nav.push(Screen.Edit(null, ItemType.NOTE, folder.name)) },
                )
            }
        }
    }
}

/** A folder: its name and count, a button for a new note in it, and (unless folded away) its notes. */
@Composable
private fun FolderCard(
    title: String,
    @DrawableRes icon: Int,
    iconTint: Color,
    notes: List<Item>,
    expanded: Boolean,
    onToggle: (() -> Unit)?,
    onAdd: (() -> Unit)?,
) {
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
    val toggleLabel = stringResource(if (expanded) R.string.collapse else R.string.expand)
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = onToggle != null, onClickLabel = toggleLabel) { onToggle?.invoke() }
                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PassIcon(icon, null, Modifier.size(22.dp), tint = iconTint)
            Spacer(Modifier.width(12.dp))
            Row(Modifier.weight(1f).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        notes.size.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (onAdd != null) {
                IconButton(onClick = onAdd) {
                    PassIcon(R.drawable.ic_add, stringResource(R.string.cd_new_note_in, title), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (onToggle != null) {
                PassIcon(
                    R.drawable.ic_expand_more,
                    null,
                    Modifier.padding(12.dp).rotate(chevron),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(bottom = 6.dp)) {
                for (note in notes) {
                    HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    NoteRow(note)
                }
            }
        }
    }
}

/** A note: its title and when it was last edited (never its text, which stays out of sight in lists). */
@Composable
private fun NoteRow(item: Item) {
    val app = LocalAppState.current
    val edited = maxOf(item.updated, item.created)
    val details = buildList {
        if (item.type == ItemType.IDENTITY) item.identity.fullName.ifBlank { item.identity.email }.takeIf { it.isNotBlank() }?.let(::add)
        if (edited > 0) {
            add(stringResource(R.string.note_edited, DateUtils.getRelativeTimeSpanString(edited, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()))
        }
        if (item.fields.isNotEmpty()) add(pluralStringResource(R.plurals.count_fields, item.fields.size, item.fields.size))
    }.joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { app.nav.push(Screen.Details(item.id)) }
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemTile(item, 36.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (details.isNotEmpty()) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (item.favorite) {
            Spacer(Modifier.width(8.dp))
            PassIcon(R.drawable.ic_star_filled, null, Modifier.size(16.dp), tint = Depth.Star)
        }
    }
}
