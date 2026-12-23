package com.programulsky.forgetmenot.ui.components

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Пункты меню строки по долгому нажатию (0.10.0): закрепить и в корзину — с
 * «Отменить», изменить — редактор записи (у сервера — свой).
 */
fun RowActions.withMenu(
    vm: MainViewModel,
    nav: Navigator,
    context: Context,
    scope: CoroutineScope,
    snackbar: SnackbarHostState,
): RowActions = RowActions(
    open = open,
    done = done,
    postpone = postpone,
    pin = { item ->
        val pinned = !item.pinned
        vm.setPinned(item.id, pinned)
        val message = context.getString(if (pinned) R.string.snack_pinned else R.string.snack_unpinned)
        scope.launch { snackbar.showUndo(message, context.getString(R.string.undo)) { vm.setPinned(item.id, !pinned) } }
    },
    edit = { item -> if (item.server != null) nav.editServer(item.id) else nav.edit(item.id) },
    trash = { item ->
        vm.trash(item.id)
        scope.launch { snackbar.showUndo(context.getString(R.string.in_trash), context.getString(R.string.undo)) { vm.restore(item.id) } }
    },
)
