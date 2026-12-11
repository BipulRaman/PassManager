package `in`.bipul.passman.ui.vault

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import `in`.bipul.passman.R
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import kotlinx.coroutines.launch

/** Moves the item at [from] to [to] (indices into this list). */
internal fun <T> MutableList<T>.moveItem(from: Int, to: Int) {
    if (from == to || from !in indices || to !in indices) return
    add(to, removeAt(from))
}

/**
 * The 2FA codes in a list the user puts in order by dragging a code by its handle. [onDone] gets the
 * item ids in the new order; [onSortAz] goes back to A–Z.
 */
@Composable
fun ReorderCodes(entries: List<TotpEntry>, onDone: (List<String>) -> Unit, onSortAz: () -> Unit) {
    val order = remember(entries) { entries.toMutableStateList() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    fun dragBy(delta: Float) {
        val id = dragging ?: return
        dragOffset += delta
        val layout = listState.layoutInfo
        val current = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        val top = current.offset + dragOffset
        val center = top + current.size / 2f
        val target = layout.visibleItemsInfo.firstOrNull { it.key != id && center >= it.offset && center <= it.offset + it.size }
        if (target != null) {
            val from = order.indexOfFirst { it.item.id == id }
            val to = order.indexOfFirst { it.item.id == target.key }
            if (from >= 0 && to >= 0) {
                order.moveItem(from, to)
                // It's laid out at the target's place from now on: keep it under the finger.
                dragOffset += current.offset - target.offset
            }
        }
        // Near an edge: scroll, so a code can go anywhere in a long list.
        val below = top + current.size - layout.viewportEndOffset
        val above = layout.viewportStartOffset - top
        val step = when {
            below > 0 -> below.coerceAtMost(48f)
            above > 0 -> -above.coerceAtMost(48f)
            else -> 0f
        }
        if (step != 0f) {
            scope.launch {
                val moved = listState.scrollBy(step)
                dragOffset += moved
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            stringResource(R.string.auth_reorder_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onSortAz) { Text(stringResource(R.string.auth_sort_az)) }
            Spacer(Modifier.weight(1f))
            Button(onClick = { onDone(order.map { it.item.id }) }) { Text(stringResource(R.string.done)) }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(order, key = { _, entry -> entry.item.id }) { index, entry ->
                val isDragged = entry.item.id == dragging
                val elevation by animateDpAsState(if (isDragged) 8.dp else 0.dp, label = "lift")
                val moveUp = stringResource(R.string.auth_move_up, entry.item.name)
                val moveDown = stringResource(R.string.auth_move_down, entry.item.name)
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (isDragged) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = elevation,
                    modifier = Modifier
                        .zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragged) dragOffset else 0f }
                        .then(if (isDragged) Modifier else Modifier.animateItem())
                        // Screen readers can't drag: they get Move up / Move down actions instead.
                        .semantics {
                            customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction(moveUp) { order.moveItem(index, index - 1); true })
                                if (index < order.lastIndex) add(CustomAccessibilityAction(moveDown) { order.moveItem(index, index + 1); true })
                            }
                        },
                ) {
                    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        PassIcon(
                            R.drawable.ic_drag_handle,
                            stringResource(R.string.auth_drag),
                            Modifier
                                .padding(start = 4.dp)
                                .pointerInput(entry.item.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            dragging = entry.item.id
                                            dragOffset = 0f
                                        },
                                        onDragEnd = {
                                            dragging = null
                                            dragOffset = 0f
                                        },
                                        onDragCancel = {
                                            dragging = null
                                            dragOffset = 0f
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragBy(amount.y)
                                        },
                                    )
                                }
                                .padding(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ItemTile(entry.item, 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).padding(top = 12.dp, bottom = 12.dp, end = 16.dp)) {
                            Text(entry.item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val account = entry.item.login.username.ifBlank { entry.secret.account }
                            if (account.isNotBlank()) {
                                Text(account, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
