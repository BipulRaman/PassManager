package `in`.bipul.passman.ui.vault

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.SearchPill
import `in`.bipul.passman.ui.components.SectionTitle
import `in`.bipul.passman.ui.components.TabHeader
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.VaultState

/** The Cards tab: payment cards only, favourites first, searchable by name, holder, brand or last digits. */
@Composable
fun CardsTab(state: VaultState.Open) {
    val app = LocalAppState.current
    var query by rememberSaveable { mutableStateOf("") }
    val cards = remember(state.revision) { search(state.active, "", Filter.CARDS, "") }
    val results = remember(state.revision, query) { search(state.active, query, Filter.CARDS, "") }
    val favorites = remember(results, query) { if (query.isBlank()) results.filter { it.favorite } else emptyList() }
    Column(Modifier.fillMaxSize()) {
        TabHeader(stringResource(R.string.tab_cards))
        if (cards.isEmpty()) {
            EmptyState(
                icon = R.drawable.ic_card,
                title = stringResource(R.string.cards_empty_title),
                text = stringResource(R.string.cards_empty_text),
            ) {
                FilledTonalButton(onClick = { app.nav.push(Screen.Edit(null, ItemType.CARD)) }) { Text(stringResource(R.string.new_card)) }
            }
            return@Column
        }
        SearchPill(query, { query = it }, stringResource(R.string.search_cards))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (results.isEmpty()) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.no_results),
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (favorites.isNotEmpty()) {
                item(key = "h-fav") { SectionTitle(stringResource(R.string.favorites)) }
                items(favorites, key = { "fav-" + it.id }) { ItemRow(it) }
                item(key = "h-all") { SectionTitle(stringResource(R.string.tab_cards)) }
            }
            items(results, key = { it.id }) { ItemRow(it) }
        }
    }
}
