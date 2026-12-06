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
            val drawable = context.packageManager.getApplicationIcon(packageName)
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
                val src = drawable.bitmap
                if (src.width <= MAX_ICON_PX && src.height <= MAX_ICON_PX) {
                    return src
                }
                val scale = MAX_ICON_PX.toFloat() / maxOf(src.width, src.height)
                val w = (src.width * scale).toInt().coerceAtLeast(1)
                val h = (src.height * scale).toInt().coerceAtLeast(1)
                return Bitmap.createScaledBitmap(src, w, h, true)
            }
            val rawW = drawable.intrinsicWidth.coerceAtLeast(1)
            val rawH = drawable.intrinsicHeight.coerceAtLeast(1)
            val scale = if (maxOf(rawW, rawH) > MAX_ICON_PX) {
                MAX_ICON_PX.toFloat() / maxOf(rawW, rawH)
            } else {
                1f
            }
            val w = (rawW * scale).toInt().coerceAtLeast(1)
            val h = (rawH * scale).toInt().coerceAtLeast(1)
            val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bm)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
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
    val context = LocalContext.current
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
                packageName != null -> AppIconBitmapCache.loadOrGet(context, packageName)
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
