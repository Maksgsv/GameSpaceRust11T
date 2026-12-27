package com.agate.gamebooster.ui.components

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

internal fun clearAppIconBitmapCache() {
    AppIconBitmapCache.clear()
}

internal fun computeCappedIconDimensions(
    intrinsicW: Int,
    intrinsicH: Int,
    maxPx: Int = 128
): Pair<Int, Int> {
    if (RustCore.isLoaded) {
        val packed = RustCore.nativeUiComputeCappedIconDims(intrinsicW, intrinsicH, maxPx)
        return (packed shr 32).toInt() to (packed and 0xFFFF_FFFFL).toInt()
    }
    val cap = maxPx.coerceAtLeast(1)
    val rawW = if (intrinsicW > 0) intrinsicW else cap
    val rawH = if (intrinsicH > 0) intrinsicH else cap
    val maxDim = maxOf(rawW, rawH)
    if (maxDim <= cap) {
        return rawW.coerceAtLeast(1) to rawH.coerceAtLeast(1)
    }
    val scale = cap.toFloat() / maxDim.toFloat()
    val w = (rawW * scale).toInt().coerceAtLeast(1)
    val h = (rawH * scale).toInt().coerceAtLeast(1)
    return w to h
}

private object AppIconBitmapCache {
    private const val MAX_ICON_PX = 128
    private val cache = LruCache<String, ImageBitmap>(64)
    private val inFlightLock = Any()
    private val inFlight = HashMap<String, Deferred<ImageBitmap?>>()
    private val iconLoadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun clear() {
        cache.evictAll()
    }

    fun getCached(packageName: String): ImageBitmap? = cache.get(packageName)

    suspend fun loadOrGet(
        context: Context,
        packageName: String
    ): ImageBitmap? {
        cache.get(packageName)?.let { return it }
        val appCtx = context.applicationContext
        val deferred = synchronized(inFlightLock) {
            cache.get(packageName)?.let { return it }
            inFlight.getOrPut(packageName) {
                iconLoadScope.async {
                    try {
                        val drawable = appCtx.packageManager.getApplicationIcon(packageName)
                        val bm = rasterizeCapped(drawable, appCtx.resources)?.asImageBitmap()
                        if (bm != null) {
                            cache.put(packageName, bm)
                        }
                        bm
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                }.also { task ->
                    task.invokeOnCompletion {
                        synchronized(inFlightLock) {
                            if (inFlight[packageName] === task) {
                                inFlight.remove(packageName)
                            }
                        }
                    }
                }
            }
        }
        return deferred.await()
    }

    fun rasterizeCapped(drawable: Drawable, resources: Resources? = null): Bitmap? {
        return try {
            if (drawable is BitmapDrawable) {
                val src: Bitmap = drawable.bitmap ?: return null
                if (src.isRecycled || src.width <= 0 || src.height <= 0) {
                    return null
                }
                val (w, h) = computeCappedIconDimensions(src.width, src.height, MAX_ICON_PX)
                if (w == src.width && h == src.height) {
                    return src
                }
                return Bitmap.createScaledBitmap(src, w, h, true)
            }
            // Clone via constantState when available so we never mutate bounds of a shared Drawable on a worker thread.
            val isolated = try {
                val state = drawable.constantState
                when {
                    state != null && resources != null -> state.newDrawable(resources).mutate()
                    state != null -> state.newDrawable().mutate()
                    else -> drawable.mutate()
                }
            } catch (_: Exception) {
                drawable
            }
            val (w, h) = computeCappedIconDimensions(
                isolated.intrinsicWidth,
                isolated.intrinsicHeight,
                MAX_ICON_PX
            )
            val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bm)
            isolated.setBounds(0, 0, canvas.width, canvas.height)
            isolated.draw(canvas)
            bm
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

@Composable
fun AppIconView(
    packageName: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    var bitmap by remember(packageName) {
        mutableStateOf(packageName?.let { AppIconBitmapCache.getCached(it) })
    }

    LaunchedEffect(packageName, appContext) {
        if (packageName == null) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = AppIconBitmapCache.getCached(packageName)
        bitmap = cached ?: AppIconBitmapCache.loadOrGet(appContext, packageName)
    }

    val resolved = bitmap
    if (resolved != null) {
        Image(
            bitmap = resolved,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    } else {
        DefaultIconBox(modifier)
    }
}

@Composable
private fun DefaultIconBox(modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = colorScheme.surfaceContainerHigh
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.SportsEsports,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
