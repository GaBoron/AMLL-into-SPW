package io.github.gaboron.amllspw.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Immutable render resources are reusable across page and popup compositions. */
internal class PlayerRenderResource<T : Any>(load: () -> T) {
    private val loaded = lazy { runCatching(load).getOrNull() }

    val failed: Boolean get() = loaded.isInitialized() && loaded.value == null

    fun preload() { loaded.value }

    @Composable
    fun rememberValue(): T? {
        if (loaded.isInitialized()) return loaded.value
        return key(this) {
            produceState<T?>(null) {
                value = withContext(Dispatchers.Default) { loaded.value }
            }.value
        }
    }
}
