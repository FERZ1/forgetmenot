package com.programulsky.forgetmenot.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.programulsky.forgetmenot.ui.components.LocalCategories
import com.programulsky.forgetmenot.ui.screens.AccountScreen
import com.programulsky.forgetmenot.ui.screens.ArchiveScreen
import com.programulsky.forgetmenot.ui.screens.CategoriesScreen
import com.programulsky.forgetmenot.ui.screens.CategoryScreen
import com.programulsky.forgetmenot.ui.screens.EditorScreen
import com.programulsky.forgetmenot.ui.screens.HomeScreen
import com.programulsky.forgetmenot.ui.screens.ItemScreen
import com.programulsky.forgetmenot.ui.screens.NotesScreen
import com.programulsky.forgetmenot.ui.screens.SearchScreen
import com.programulsky.forgetmenot.ui.screens.SettingsScreen
import com.programulsky.forgetmenot.ui.screens.TrashScreen
import kotlinx.coroutines.flow.MutableStateFlow

class Navigator(private val nav: NavHostController) {
    fun back() {
        nav.popBackStack()
    }

    fun open(id: String) = nav.navigate("item/$id") { launchSingleTop = true }

    fun edit(id: String) = nav.navigate("edit/$id")

    /** Новая запись; [categoryId] — сразу в этой категории. */
    fun create(categoryId: String? = null) = nav.navigate(if (categoryId == null) "new" else "new?category=$categoryId")

    fun search() = nav.navigate("search") { launchSingleTop = true }

    fun categories() = nav.navigate("categories") { launchSingleTop = true }

    fun category(id: String) = nav.navigate("category/$id") { launchSingleTop = true }

    fun notes() = nav.navigate("notes")

    fun archive() = nav.navigate("archive")

    fun trash() = nav.navigate("trash")

    fun settings() = nav.navigate("settings") { launchSingleTop = true }

    fun account() = nav.navigate("account") { launchSingleTop = true }
}

@Composable
fun AppNav(vm: MainViewModel, openRequests: MutableStateFlow<String?>) {
    val controller = rememberNavController()
    val nav = remember(controller) { Navigator(controller) }

    // Открыть задачу из уведомления или окна напоминания.
    val openId by openRequests.collectAsStateWithLifecycle()
    LaunchedEffect(openId) {
        val id = openId ?: return@LaunchedEffect
        nav.open(id)
        openRequests.value = null
    }

    // Категории нужны строкам списков и карточкам на всех экранах.
    val categories by vm.categories.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalCategories provides categories) {
        NavHost(navController = controller, startDestination = "home") {
            composable("home") { HomeScreen(vm, nav) }
            composable("item/{id}") { entry -> ItemScreen(vm, entry.arguments?.getString("id").orEmpty(), nav) }
            composable("edit/{id}") { entry -> EditorScreen(vm, entry.arguments?.getString("id"), nav) }
            composable(
                "new?category={category}",
                arguments = listOf(
                    navArgument("category") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry -> EditorScreen(vm, null, nav, categoryId = entry.arguments?.getString("category")) }
            composable("notes") { NotesScreen(vm, nav) }
            composable("archive") { ArchiveScreen(vm, nav) }
            composable("trash") { TrashScreen(vm, nav) }
            composable("settings") { SettingsScreen(vm, nav) }
            composable("account") { AccountScreen(vm, nav) }
            composable("search") { SearchScreen(vm, nav) }
            composable("categories") { CategoriesScreen(vm, nav) }
            composable("category/{id}") { entry -> CategoryScreen(vm, entry.arguments?.getString("id").orEmpty(), nav) }
        }
    }
}

/** Счётчик возвращений на экран: разрешения могли поменять в системных настройках. */
@Composable
fun rememberResumeTick(): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return tick
}
