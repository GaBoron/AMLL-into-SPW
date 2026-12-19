package io.github.gaboron.amllspw.poetry

import com.google.gson.Gson
import io.github.gaboron.amllspw.core.NativeHandle
import io.github.gaboron.amllspw.core.NativeCore

internal data class Poem(val title: String, val author: String, val collection: String, val paragraphs: List<String>) {
    val text: String get() = paragraphs.joinToString("\n")
}

private object NativePoetry {
    init { NativeCore.load() }
    external fun create(): Long
    external fun release(id: Long)
    external fun select(id: Long, key: String, next: Boolean): String
}

internal class TrackPoems : AutoCloseable {
    private val session = NativeHandle(NativePoetry.create(), NativePoetry::release)
    private val gson = Gson()
    private fun select(key: String, next: Boolean) = session.access { id ->
        gson.fromJson(NativePoetry.select(id, key, next), Poem::class.java)
    }
    fun forTrack(trackKey: String) = select(trackKey, false)
    fun next(trackKey: String) = select(trackKey, true)
    override fun close() = session.close()
}
