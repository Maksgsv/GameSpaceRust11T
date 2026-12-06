package com.agate.gamebooster.ui.components

import android.content.Context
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun clearAppIconBitmapCache() {
    AppIconBitmapCache.clear()
}

internal fun computeCappedIconDimensions(
    intrinsicW: Int,
    intrinsicH: Int,
    maxPx: Int = 128
): Pair<Int, Int> {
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

    fun clear() {
        cache.evictAll()
    }

    fun getCached(packageName: String): ImageBitmap? = cache.get(packageName)

    suspend fun loadOrGet(
        context: Context,
        packageName: String
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get(packageName)?.let { return@withContext it }
        try {
            val drawable = context.applicationContext.packageManager.getApplicationIcon(packageName)
            val bm = rasterizeCapped(drawable)?.asImageBitmap()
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
    }

    fun rasterizeCapped(drawable: Drawable): Bitmap? {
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
            val (w, h) = computeCappedIconDimensions(
                drawable.intrinsicWidth,
                drawable.intrinsicHeight,
                MAX_ICON_PX
            )
            val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bm)
            val prevBounds = drawable.copyBounds()
            try {
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
            } finally {
                drawable.bounds = prevBounds
            }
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
    drawable: Drawable?,
    modifier: Modifier = Modifier,
    packageName: String? = null
) {
    val appContext = LocalContext.current.applicationContext
    val initialBitmap = remember(packageName, drawable) {
        if (drawable == null) packageName?.let { AppIconBitmapCache.getCached(it) } else null
    }
    val bitmap by produceState(initialValue = initialBitmap, key1 = packageName, key2 = drawable) {
        val cached = if (drawable == null) packageName?.let { AppIconBitmapCache.getCached(it) } else null
        value = cached
        if (cached == null) {
            value = when {
                drawable != null -> withContext(Dispatchers.Default) {
                    AppIconBitmapCache.rasterizeCapped(drawable)?.asImageBitmap()
                }
                packageName != null -> AppIconBitmapCache.loadOrGet(appContext, packageName)
                else -> null
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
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
