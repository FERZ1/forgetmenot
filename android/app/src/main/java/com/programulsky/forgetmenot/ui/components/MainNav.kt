package com.programulsky.forgetmenot.ui.components

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.theme.LocalPalette

/** Разделы нижнего меню — как на макете «Экраны forgetmenot»: Сегодня, Календарь, Поиск, Ещё. */
enum class Tab(val route: String, @StringRes val label: Int, val icon: ImageVector) {
    TODAY("home", R.string.nav_today, Icons.AutoMirrored.Filled.List),
    CALENDAR("calendar", R.string.calendar, Icons.Filled.DateRange),
    SEARCH("search", R.string.search, Icons.Filled.Search),
    MORE("more", R.string.nav_more, Icons.Filled.Menu),
}

/** Нижнее меню. Каждый раздел помнит, где в нём остановились. */
@Composable
fun MainNavBar(current: Tab, nav: Navigator) {
    val p = LocalPalette.current
    NavigationBar(containerColor = p.surface) {
        for (tab in Tab.entries) {
            NavigationBarItem(
                selected = tab == current,
                onClick = { if (tab != current) nav.tab(tab.route) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(stringResource(tab.label)) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = p.accent,
                    selectedTextColor = p.accent,
                    indicatorColor = p.accentSoft,
                    unselectedIconColor = p.ink3,
                    unselectedTextColor = p.ink3,
                ),
            )
        }
    }
}
