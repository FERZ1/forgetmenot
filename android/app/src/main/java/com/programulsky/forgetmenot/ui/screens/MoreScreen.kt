package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.ServerRules
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.MainNavBar
import com.programulsky.forgetmenot.ui.components.Tab
import com.programulsky.forgetmenot.ui.theme.LocalPalette

/** «Ещё»: всё, что не поместилось в нижнее меню, — платежи, серверы, категории, заметки, выполненные, корзина, настройки. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreScreen(vm: MainViewModel, nav: Navigator) {
    val items by vm.items.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val all = items.orEmpty()
    val notes = remember(all) { Lists.notes(all).size }
    val archive = remember(all) { Lists.archive(all).size }
    val trash = remember(all) { Lists.trash(all).size }
    // Платежи: просроченные и ближайшие 30 дней.
    val payments = remember(all) { MoneyRules.overview(all, java.time.Instant.now()).let { it.overdue.size + it.soon.size } }
    // Серверы (этап 8): раздел виден, если включён или серверы уже есть; число — в работе.
    val servers = remember(all) { all.count(ServerRules::isActive) }
    val showServers = ServerRules.visible(settings.servers, all)

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.nav_more)) }) },
        bottomBar = { MainNavBar(Tab.MORE, nav) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            MoreRow(stringResource(R.string.payments_title), payments) { nav.payments() }
            if (showServers) MoreRow(stringResource(R.string.servers_title), servers) { nav.servers() }
            MoreRow(stringResource(R.string.categories), categories.size) { nav.categories() }
            MoreRow(stringResource(R.string.nav_notes), notes) { nav.notes() }
            MoreRow(stringResource(R.string.nav_archive), archive) { nav.archive() }
            MoreRow(stringResource(R.string.nav_trash), trash) { nav.trash() }
            Spacer(Modifier.height(16.dp))
            MoreRow(stringResource(R.string.nav_settings), null) { nav.settings() }
        }
    }
}

@Composable
private fun MoreRow(title: String, count: Int?, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = p.ink, modifier = Modifier.weight(1f))
        if (count != null && count > 0) {
            Text(count.toString(), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
        }
        Text("  ›", style = MaterialTheme.typography.bodyLarge, color = p.ink3)
    }
}
