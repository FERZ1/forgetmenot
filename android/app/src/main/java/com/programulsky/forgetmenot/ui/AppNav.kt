package com.programulsky.forgetmenot.ui

import androidx.compose.runtime.Composable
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
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.programulsky.forgetmenot.ui.screens.AccountScreen
import com.programulsky.forgetmenot.ui.screens.ArchiveScreen
import com.programulsky.forgetmenot.ui.screens.EditorScreen
import com.programulsky.forgetmenot.ui.screens.HomeScreen
import com.programulsky.forgetmenot.ui.screens.ItemScreen
import com.programulsky.forgetmenot.ui.screens.NotesScreen
import com.programulsky.forgetmenot.ui.screens.SettingsScreen
import com.programulsky.forgetmenot.ui.screens.TrashScreen
import kotlinx.coroutines.flow.MutableStateFlow

class Navigator(private val nav: NavHostController) {
    fun back() {
        nav.popBackStack()
    }

    fun open(id: String) = nav.navigate("item/$id") { launchSingleTop = true }

    fun edit(id: String) = nav.navigate("edit/$id")

    fun create() = nav.navigate("new")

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

    NavHost(navController = controller, startDestination = "home") {
        composable("home") { HomeScreen(vm, nav) }
        composable("item/{id}") { entry -> ItemScreen(vm, entry.arguments?.getString("id").orEmpty(), nav) }
        composable("edit/{id}") { entry -> EditorScreen(vm, entry.arguments?.getString("id"), nav) }
        composable("new") { EditorScreen(vm, null, nav) }
        composable("notes") { NotesScreen(vm, nav) }
        composable("archive") { ArchiveScreen(vm, nav) }
        composable("trash") { TrashScreen(vm, nav) }
        composable("settings") { SettingsScreen(vm, nav) }
        composable("account") { AccountScreen(vm, nav) }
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
