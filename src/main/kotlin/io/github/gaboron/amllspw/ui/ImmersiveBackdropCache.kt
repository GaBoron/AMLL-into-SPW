package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.diagnostics.AmllLog
import androidx.compose.runtime.*
import androidx.compose.ui.unit.IntSize
import io.github.gaboron.amllspw.cover.ImmersiveBackdropPlate
import io.github.gaboron.amllspw.cover.ImmersiveBackdropTone
import io.github.gaboron.amllspw.cover.ImmersiveToneMask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Rect

/** Owns one layout's baked background and releases it when that layout leaves composition. */
internal class ImmersiveBackdropCache : AutoCloseable {
    var canBake by mutableStateOf(false)
    var needsRaster by mutableStateOf(false)
        private set
    private var raster by mutableStateOf<ImmersiveBackdropPlate?>(null)
    private var gpuContext: DirectContext? = null
    private var gpuPlate: ImmersiveBackdropPlate? = null

    fun plateFor(canvas: Canvas, bake: (DirectContext) -> ImmersiveBackdropPlate): ImmersiveBackdropPlate? {
        if (!canBake) return null
        raster?.let { return it }
        val context = canvas.recordingContext
        if (context == null) {
            // A Compose picture recording has no GPU context. Use a portable CPU image.
            needsRaster = true
            return null
        }
        if (gpuContext != context) {
            gpuPlate?.close()
            gpuContext = context
            gpuPlate = try {
                bake(context)
            } catch (_: Exception) {
                needsRaster = true
                null
            }
        }
        return gpuPlate
    }

    fun installRaster(plate: ImmersiveBackdropPlate) {
        gpuPlate?.close()
        gpuPlate = null
        raster = plate
        needsRaster = false
    }

    override fun close() {
        canBake = false
        gpuPlate?.close()
        gpuPlate = null
        val portable = raster
        raster = null
        portable?.close()
    }
}

@Composable
internal fun rememberImmersiveBackdropCache(artwork: ImmersiveArtwork, size: IntSize, anchor: Rect,
    tone: ImmersiveBackdropTone?, mask: ImmersiveToneMask, settled: Boolean): ImmersiveBackdropCache {
    val cache = remember(artwork, size, anchor, tone, mask) { ImmersiveBackdropCache() }
    DisposableEffect(cache) { onDispose(cache::close) }
    if (settled) VisiblePlayerEffect(cache) {
        // Coalesce resize and lyric-layout changes without delaying the live background.
        delay(120)
        cache.canBake = true
        snapshotFlow { cache.needsRaster }.first { it }
        var prepared: ImmersiveBackdropPlate? = null
        try {
            withContext(Dispatchers.Default) {
                prepared = ImmersiveBackdropPlate.rasterize(artwork.effect, artwork.cover, size.width, size.height,
                    anchor, tone, mask) { ensureActive() }
            }
            cache.installRaster(prepared ?: return@VisiblePlayerEffect)
            prepared = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AmllLog.warn("沉浸背景缓存生成失败", error)
        } finally {
            prepared?.close()
        }
    }
    return cache
}
