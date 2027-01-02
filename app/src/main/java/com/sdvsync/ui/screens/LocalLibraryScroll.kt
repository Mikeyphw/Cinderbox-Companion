package com.sdvsync.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import com.sdvsync.ui.viewmodels.ModManagerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val rows by rememberUpdatedState(state.folderProjection.rows)
    val currentDuplicates by rememberUpdatedState(duplicates)
    val ready by rememberUpdatedState(!state.projectionPending && !state.isLoading && state.error == null)
    LaunchedEffect(model, scope, surface, scroll) {
        if (scope == null) return@LaunchedEffect
        snapshotFlow { ready && scroll.layoutInfo.totalItemsCount > 0 &&
            scroll.layoutInfo.totalItemsCount >= rows.size + trailingItems }.first { it }
        if (saved?.key != null) {
            // Locate only the saved anchor, off the UI thread. No full key map
            // is allocated on every new filter or library projection.
            val capturedRows = rows
            val capturedDuplicates = currentDuplicates
            val index = withContext(Dispatchers.Default) {
                capturedRows.indexOfFirst { localFolderRowKey(it, capturedDuplicates) == saved.key }
            }
            if (index >= 0 && ready && rows === capturedRows && currentDuplicates == capturedDuplicates) {
                val prefix = scroll.layoutInfo.totalItemsCount - capturedRows.size - trailingItems
                if (prefix >= 0) scroll.scrollToItem(prefix + index, saved.offset)
            }
        }
        snapshotFlow {
            val layout = scroll.layoutInfo
            if (!ready || scroll.isScrollInProgress || layout.totalItemsCount == 0) null
            else {
                val first = layout.visibleItemsInfo.firstOrNull { it.index == scroll.firstVisibleItemIndex }
                val prefix = layout.totalItemsCount - rows.size - trailingItems
                val row = if (prefix >= 0) rows.getOrNull(scroll.firstVisibleItemIndex - prefix) else null
                val stableKey = (first?.key as? String)?.takeIf {
                    row != null && it == localFolderRowKey(row, currentDuplicates)
                }
                ModManagerViewModel.LocalViewport(stableKey, scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset)
            }
        }.collect { it?.let { position -> model.saveLocalViewport(scope, surface, position) } }
    }
    return scroll
}
