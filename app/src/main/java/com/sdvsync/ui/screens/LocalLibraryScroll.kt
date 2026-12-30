package com.sdvsync.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import com.sdvsync.ui.viewmodels.ModManagerState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect

/**
 * Stable lazy keys handle live reordering. A scope-bound viewport survives screen/tab
 * recreation in the shared ViewModel; restore by key when the projected row still exists.
 */
@Composable
internal fun rememberLocalLibraryScroll(model: ModManagerViewModel, state: ModManagerState,
    surface: String, duplicates: Set<String>, trailingItems: Int): LazyListState {
    val scope = state.folderScope
    val saved = remember(model, scope, surface) { model.localViewport(scope, surface) }
    val scroll = key(scope, surface) {
        rememberSaveable(saver = LazyListState.Saver) {
            LazyListState(saved?.index ?: 0, saved?.offset ?: 0)
        }
    }
    val positions = remember(state.folderProjection.rows, duplicates) {
        state.folderProjection.rows.mapIndexed { index, row -> localFolderRowKey(row, duplicates) to index }.toMap()
    }
    val currentKeys by rememberUpdatedState(positions)
    val ready by rememberUpdatedState(!state.projectionPending && !state.isLoading && state.error == null)
    LaunchedEffect(model, scope, surface, scroll) {
        if (scope == null) return@LaunchedEffect
        snapshotFlow { ready && scroll.layoutInfo.totalItemsCount > 0 &&
            scroll.layoutInfo.totalItemsCount >= currentKeys.size + trailingItems }.first { it }
        if (saved?.key != null) {
            val index = currentKeys[saved.key]
            if (index != null) {
                val prefix = scroll.layoutInfo.totalItemsCount - currentKeys.size - trailingItems
                scroll.scrollToItem((prefix + index).coerceAtLeast(0), saved.offset)
            }
        }
        snapshotFlow {
            val layout = scroll.layoutInfo
            if (!ready || scroll.isScrollInProgress || layout.totalItemsCount == 0) null
            else {
                val first = layout.visibleItemsInfo.firstOrNull { it.index == scroll.firstVisibleItemIndex }
                val stableKey = (first?.key as? String)?.takeIf { it in currentKeys }
                ModManagerViewModel.LocalViewport(stableKey, scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset)
            }
        }.collect { it?.let { position -> model.saveLocalViewport(scope, surface, position) } }
    }
    return scroll
}
