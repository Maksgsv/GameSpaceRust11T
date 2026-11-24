package com.agate.gamebooster.ui.theme.liquid

import android.graphics.LinearGradient
import android.graphics.RuntimeShader
import android.graphics.Shader as AndroidShader
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.agate.gamebooster.ui.theme.AospSurfaceContainer
import com.agate.gamebooster.ui.theme.AppThemeMode
import com.agate.gamebooster.ui.theme.LocalAppTheme
import com.agate.gamebooster.ui.theme.LocalThemePalette

/**
 * Native AGSL 3D Liquid Glass Shader (Full 360° Perimeter Lighting across 8 Corners & Edges)
 * 
 * Features:
 * - Signed Distance Field (SDF) rounded box perimeter with anti-aliasing
 * - True 3D spherical lens bevel model (curveZ = sqrt(1.0 - (1.0 - t)^2))
 * - Concentric inner corner radius matching outer perimeter (R_inner = R_outer - bevelWidth)
 * - 360° Continuous perimeter lighting encompassing 8 cardinal & intercardinal points:
 *   (Atas, Kanan Atas, Kanan, Kanan Bawah, Bawah, Kiri Bawah, Kiri, Kiri Atas)
 * - Continuous harmonic fluid refraction (100% clean, zero hash grain)
 * - Theme-tinted caustic refraction and dynamic specular sheen
 * - Specular reflection, dynamic Fresnel sheen, and soft shadow falloff
 */
const val LIQUID_GLASS_AGSL = """
    uniform float2 uResolution;
    uniform float uLightNormX;
    uniform float uCornerRadius;
    uniform float3 uCausticColor;

    float sdRoundedBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + r;
        return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
    }

    half4 main(float2 fragCoord) {
        float2 halfRes = uResolution * 0.5;
        float2 p = fragCoord - halfRes;
        float cornerRadius = uCornerRadius > 0.0 ? uCornerRadius : 55.0;

        float d = sdRoundedBox(p, halfRes, cornerRadius);
        float alpha = smoothstep(1.0, -1.0, d);
        if (alpha <= 0.0) {
            return half4(0.0);
        }

        float edgeDist = max(-d, 0.0);
        float bevelWidth = cornerRadius * 0.25;
        float t = smoothstep(0.0, 1.0, clamp(edgeDist / bevelWidth, 0.0, 1.0));

        // 3D Spherical lens curvature model
        float curveZ = sqrt(1.0 - (1.0 - t) * (1.0 - t));

        float eps = 1.0;
        float dx = sdRoundedBox(p + float2(eps, 0.0), halfRes, cornerRadius) -
                   sdRoundedBox(p - float2(eps, 0.0), halfRes, cornerRadius);
        float dy = sdRoundedBox(p + float2(0.0, eps), halfRes, cornerRadius) -
                   sdRoundedBox(p - float2(0.0, eps), halfRes, cornerRadius);
        float2 grad = normalize(float2(dx, dy) + float2(0.0001, 0.0001));

        // Pristine, noise-free optical surface normal
        float3 N = normalize(float3(-grad * (1.0 - t), curveZ));

        // Dynamic incident lighting following full 360-degree perimeter traversal
        // uLightNormX: 0.0=top, 0.125=top-right, 0.25=right, 0.375=bottom-right,
        //              0.5=bottom, 0.625=bottom-left, 0.75=left, 0.875=top-left, 1.0=top
        float angle = uLightNormX * 6.2831853;
        float2 lightDir = float2(sin(angle), -cos(angle));

        float3 L = normalize(float3(lightDir.x * 0.75, lightDir.y * 0.75, 0.75));
        float3 V = float3(0.0, 0.0, 1.0);
        float3 R = reflect(-L, N);

        // Specular with dimmed center interior: drops from 1.0 at outer bevel edge to 0.0 in center
        float specCenterAtten = pow(1.0 - t, 2.0);
        float spec = pow(max(dot(R, V), 0.0), 16.0) * specCenterAtten;

        float2 lightTarget = lightDir * (halfRes * 0.80);
        float distFromLight = length(p - lightTarget);
        float edgeWeight = smoothstep(-0.1, 0.6, dot(grad, lightDir));
        // Deeply dim the light spot when at titik tengah (top/bottom center, sin(angle) ~ 0)
        // Redupkan titik tengah secara signifikan: dari 1.0 menjadi 0.15 (85% redup)
        float centerDim = mix(0.15, 1.0, pow(abs(sin(angle)), 0.65));
        float lightSheen = exp(-distFromLight * distFromLight / 3600.0) * (1.0 - t) * edgeWeight * centerDim;

        float fresnel = pow(1.0 - max(N.z, 0.0), 2.5);

        // Silky smooth harmonic liquid refraction (zero noise grain, perfectly continuous)
        float2 uv = p / max(halfRes.y, 1.0);
        float fluid = sin(uv.x * 1.5 + uv.y * 1.2) * 0.5 + cos(uv.x * 1.1 - uv.y * 1.4) * 0.5;
        float caustic = exp(-fluid * fluid * 3.5) * (1.0 - t * 0.90);

        // Deep, dark obsidian glass body in center for enhanced contrast and readability
        float glassAlpha = mix(0.86, 0.92, t);
        half4 glassColor = half4(0.04, 0.05, 0.04, glassAlpha);

        half4 specularGlint = half4(1.0, 1.0, 1.0, 1.0) * (spec * 0.40 + fresnel * 0.20 + lightSheen * 0.50);
        half4 liquidCaustic = half4(uCausticColor, 1.0) * (caustic * 0.12);

        float shadowEdge = max(dot(grad, -L.xy), 0.0) * (1.0 - t) * 0.12;
        glassColor.rgb -= half3(shadowEdge);

        return (glassColor + liquidCaustic + specularGlint) * alpha;
    }
"""

@Composable
fun rememberLiquidGlassBrush(
    normalizedX: Float = 0.0f,
    cornerRadiusPx: Float = 55f,
    causticColor: Color = LocalThemePalette.current.primaryContainer
): Brush {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember {
            try {
                RuntimeShader(LIQUID_GLASS_AGSL)
            } catch (e: Throwable) {
                null
            }
        }
        if (shader != null) {
            val r = causticColor.red
            val g = causticColor.green
            val b = causticColor.blue
            return remember(shader, normalizedX, cornerRadiusPx, r, g, b) {
                object : ShaderBrush() {
                    override fun createShader(size: Size): AndroidShader {
                        shader.setFloatUniform("uResolution", size.width, size.height)
                        shader.setFloatUniform("uLightNormX", normalizedX.coerceIn(0f, 1f))
                        shader.setFloatUniform("uCornerRadius", cornerRadiusPx)
                        shader.setFloatUniform("uCausticColor", r, g, b)
                        return shader
                    }
                }
            }
        }
    }
    return remember(normalizedX) { createFallbackLiquidGlassBrush(normalizedX) }
}

private fun createFallbackLiquidGlassBrush(normalizedX: Float = 0.0f): Brush {
    val angle = normalizedX.coerceIn(0f, 1f) * 6.2831853f
    val lightCenterX = 140f + 100f * kotlin.math.sin(angle)
    val lightCenterY = 140f - 100f * kotlin.math.cos(angle)
    return Brush.radialGradient(
        colors = listOf(
            Color(0xCC1A241C),
            Color(0xDB121814),
            Color(0xEB0A0D0B)
        ),
        center = Offset(lightCenterX, lightCenterY),
        radius = 280f
    )
}

@Composable
fun rememberLiquidBorderBrush(
    normalizedX: Float = 0.0f,
    tintColor: Color = LocalThemePalette.current.glassBorderTint
): Brush {
    val clampedNormX = normalizedX.coerceIn(0f, 1f)
    return remember(clampedNormX, tintColor) {
        val tintArgb = tintColor.toArgb()
        val angle = clampedNormX * 6.2831853f
        val sinA = kotlin.math.sin(angle)
        val cosA = -kotlin.math.cos(angle)

        // At titik tengah (sinA ~ 0, top/bottom center), dim border highlight alpha down to 0x33 (20%)
        // At corners and sides, alpha scales up to 0xCC (80%) for crisp crystalline glint
        val centerPointDim = kotlin.math.abs(sinA).coerceIn(0f, 1f)
        val highlightAlpha = (0x33 + (0x99 * centerPointDim)).toInt()
        val highlightColor = (highlightAlpha shl 24) or 0x00FFFFFF

        object : ShaderBrush() {
            override fun createShader(size: Size): AndroidShader {
                val halfW = size.width / 2f
                val halfH = size.height / 2f

                val startX = halfW + sinA * halfW
                val startY = halfH + cosA * halfH
                val endX = halfW - sinA * halfW
                val endY = halfH - cosA * halfH

                return LinearGradient(
                    startX, startY,
                    endX, endY,
                    intArrayOf(
                        highlightColor,
                        tintArgb,
                        0x22FFFFFF.toInt(),
                        0x38000000.toInt()
                    ),
                    floatArrayOf(0.0f, 0.28f, 0.70f, 1.0f),
                    AndroidShader.TileMode.CLAMP
                )
            }
        }
    }
}

val LiquidGlassHudShadow = Shadow(
    color = Color(0xCC000000),
    offset = Offset(0f, 1f),
    blurRadius = 2f
)

/**
 * Reusable Liquid Glass Container for Panels, Cards, Dialogs, and Floating Overlays
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    backgroundColor: Color = Color(0xF20F1511),
    borderWidth: Dp = 1.2.dp,
    normalizedLightX: Float = 0.0f,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val cornerRadiusPx = remember(shape, density) {
        with(density) {
            try {
                (shape as? RoundedCornerShape)?.topStart?.toPx(Size(400f, 400f), density) ?: 55f
            } catch (e: Throwable) {
                55f
            }
        }
    }
    val glassBrush = rememberLiquidGlassBrush(normalizedLightX, cornerRadiusPx)
    val borderBrush = rememberLiquidBorderBrush(normalizedLightX)

    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = Color.Transparent,
            modifier = modifier
                .clip(shape)
                .background(backgroundColor)
                .background(glassBrush)
                .border(borderWidth, borderBrush, shape),
            content = content
        )
    } else {
        Box(
            modifier = modifier
                .clip(shape)
                .background(backgroundColor)
                .background(glassBrush)
                .border(borderWidth, borderBrush, shape)
        ) {
            content()
        }
    }
}

/**
 * Adaptive Surface: Seamlessly renders standard AOSP Material 3 container in AOSP mode,
 * or 3D Liquid Glass HUD in Liquid mode.
 */
@Composable
fun AdaptiveSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    color: Color = AospSurfaceContainer,
    border: BorderStroke? = null,
    normalizedLightX: Float = 0.0f,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val themeMode = LocalAppTheme.current

    if (themeMode == AppThemeMode.LIQUID) {
        val liquidBgColor = if (color != AospSurfaceContainer && color != Color.Unspecified) color else Color(0xF20F1511)
        LiquidGlassSurface(
            modifier = modifier,
            shape = shape,
            backgroundColor = liquidBgColor,
            borderWidth = 1.2.dp,
            normalizedLightX = normalizedLightX,
            onClick = onClick,
            content = content
        )
    } else {
        if (onClick != null) {
            Surface(
                onClick = onClick,
                modifier = modifier,
                shape = shape,
                color = color,
                border = border,
                content = content
            )
        } else {
            Surface(
                modifier = modifier,
                shape = shape,
                color = color,
                border = border,
                content = content
            )
        }
    }
}
