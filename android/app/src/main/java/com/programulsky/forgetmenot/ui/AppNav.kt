package com.programulsky.forgetmenot.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import com.programulsky.forgetmenot.ui.screens.CalendarScreen
import com.programulsky.forgetmenot.ui.screens.CategoriesScreen
import com.programulsky.forgetmenot.ui.screens.CategoryScreen
import com.programulsky.forgetmenot.ui.screens.EditorScreen
import com.programulsky.forgetmenot.ui.screens.HomeScreen
import com.programulsky.forgetmenot.ui.screens.ItemScreen
import com.programulsky.forgetmenot.ui.screens.MoreScreen
import com.programulsky.forgetmenot.ui.screens.ExpenseScreen
import com.programulsky.forgetmenot.ui.screens.NotesScreen
import com.programulsky.forgetmenot.ui.screens.PaymentsScreen
import com.programulsky.forgetmenot.ui.screens.SearchScreen
import com.programulsky.forgetmenot.ui.screens.ServerEditorScreen
import com.programulsky.forgetmenot.ui.screens.ServersScreen
import com.programulsky.forgetmenot.ui.screens.SettingsPage
import com.programulsky.forgetmenot.ui.screens.SettingsScreen
import com.programulsky.forgetmenot.ui.screens.TrashScreen
import com.programulsky.forgetmenot.ui.screens.WelcomeScreen
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

private const val FADE_MS = 200

/** Что открыть, когда приложение позвали снаружи: задачу (уведомление, виджет) или новую запись (плюс виджета). */
sealed interface OpenRequest {
    data class OpenItem(val id: String) : OpenRequest

    data object NewEntry : OpenRequest
}

class Navigator(private val nav: NavHostController) {
    fun back() {
        nav.popBackStack()
    }

    fun open(id: String) = nav.navigate("item/$id") { launchSingleTop = true }

    fun edit(id: String) = nav.navigate("edit/$id")

    /**
     * Новая запись; [categoryId] — сразу в этой категории, [day] — на этот день
     * (из календаря), [note] — заметкой без срока (из «Заметок»).
     */
    fun create(categoryId: String? = null, day: LocalDate? = null, note: Boolean = false) {
        val args = listOfNotNull(
            categoryId?.let { "category=$it" },
            day?.let { "day=${it.toEpochDay()}" },
            "note=true".takeIf { note },
        )
        nav.navigate(if (args.isEmpty()) "new" else "new?" + args.joinToString("&"))
    }

    /**
     * Раздел нижнего меню. Остальные разделы не копятся в истории: «Назад»
     * из любого ведёт на «Сегодня», а каждый раздел помнит, где в нём остановились.
     */
    fun tab(route: String) = nav.navigate(route) {
        popUpTo("home") { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    fun categories() = nav.navigate("categories") { launchSingleTop = true }

    fun category(id: String) = nav.navigate("category/$id") { launchSingleTop = true }

    fun notes() = nav.navigate("notes")

    /** Платежи и траты (этап 6). */
    fun payments() = nav.navigate("payments") { launchSingleTop = true }

    /** Новый платёж: завтра в 10:00, напоминания как в платёжном боте, тихо. */
    fun newPayment() = nav.navigate("new?payment=true")

    /** Записать трату. */
    fun expense() = nav.navigate("expense")

    /** Серверы (этап 8). */
    fun servers() = nav.navigate("servers") { launchSingleTop = true }

    /** Новый сервер. */
    fun newServer() = nav.navigate("server")

    /** Правка сервера — или платёж, который делают сервером. */
    fun editServer(id: String) = nav.navigate("server/$id")

    fun archive() = nav.navigate("archive")

    fun trash() = nav.navigate("trash")

    /** Настройки: без раздела — список разделов (0.10.0). */
    fun settings(page: SettingsPage? = null) =
        if (page == null) nav.navigate("settings") { launchSingleTop = true } else nav.navigate("settings/${page.key}")

    fun account() = nav.navigate("account") { launchSingleTop = true }
}

@Composable
fun AppNav(vm: MainViewModel, openRequests: MutableStateFlow<OpenRequest?>) {
    val controller = rememberNavController()
    val nav = remember(controller) { Navigator(controller) }

    // Стартовый экран «Вход / Регистрация» (0.5.1) — пока телефон не вошёл и не
    // выбрали «Пока без сервера».
    val account by vm.account.collectAsStateWithLifecycle()
    val welcomeSkipped by vm.welcomeSkipped.collectAsStateWithLifecycle()
    val showWelcome = account == null && !welcomeSkipped

    // Открыть задачу из уведомления, окна напоминания или виджета; плюс виджета — новая запись.
    // Пока виден стартовый экран, просьба ждёт: экранов задач ещё нет.
    val request by openRequests.collectAsStateWithLifecycle()
    LaunchedEffect(request, showWelcome) {
        if (showWelcome) return@LaunchedEffect
        when (val r = request ?: return@LaunchedEffect) {
            is OpenRequest.OpenItem -> nav.open(r.id)
            OpenRequest.NewEntry -> nav.create()
        }
        openRequests.value = null
    }

    // Категории нужны строкам списков и карточкам на всех экранах.
    val categories by vm.categories.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalCategories provides categories) {
        if (showWelcome) {
            WelcomeScreen(vm)
        } else {
            // Короткое растворение вместо стандартных 0,7 с: разделы нижнего меню переключаются сразу.
            NavHost(
                navController = controller,
                startDestination = "home",
                enterTransition = { fadeIn(animationSpec = tween(FADE_MS)) },
                exitTransition = { fadeOut(animationSpec = tween(FADE_MS)) },
            ) {
                composable("home") { HomeScreen(vm, nav) }
                composable("calendar") { CalendarScreen(vm, nav) }
                composable("search") { SearchScreen(vm, nav) }
                composable("more") { MoreScreen(vm, nav) }
                composable("item/{id}") { entry -> ItemScreen(vm, entry.arguments?.getString("id").orEmpty(), nav) }
                composable("edit/{id}") { entry -> EditorScreen(vm, entry.arguments?.getString("id"), nav) }
                composable(
                    "new?category={category}&day={day}&payment={payment}&note={note}",
                    arguments = listOf(
                        navArgument("category") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("day") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("payment") {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument("note") {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { entry ->
                    val day = entry.arguments?.getString("day")?.toLongOrNull()?.let { LocalDate.ofEpochDay(it) }
                    EditorScreen(
                        vm, null, nav,
                        categoryId = entry.arguments?.getString("category"),
                        day = day,
                        payment = entry.arguments?.getBoolean("payment") ?: false,
                        note = entry.arguments?.getBoolean("note") ?: false,
                    )
                }
                composable("payments") { PaymentsScreen(vm, nav) }
                composable("expense") { ExpenseScreen(vm, nav) }
                composable("servers") { ServersScreen(vm, nav) }
                composable("server") { ServerEditorScreen(vm, null, nav) }
                composable("server/{id}") { entry -> ServerEditorScreen(vm, entry.arguments?.getString("id"), nav) }
                composable("notes") { NotesScreen(vm, nav) }
                composable("archive") { ArchiveScreen(vm, nav) }
                composable("trash") { TrashScreen(vm, nav) }
                composable("settings") { SettingsScreen(vm, nav) }
                composable("settings/{page}") { entry -> SettingsScreen(vm, nav, SettingsPage.of(entry.arguments?.getString("page"))) }
                composable("account") { AccountScreen(vm, nav) }
                composable("categories") { CategoriesScreen(vm, nav) }
                composable("category/{id}") { entry -> CategoryScreen(vm, entry.arguments?.getString("id").orEmpty(), nav) }
            }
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
