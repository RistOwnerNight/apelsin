package ru.mesh.expressive.feature.wrapped

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.mesh.expressive.ui.components.LocalSpringPhysicsEnabled
import ru.mesh.expressive.ui.components.expressiveBounceClick
import ru.mesh.expressive.ui.theme.LocalIsDarkTheme
import ru.mesh.expressive.ui.theme.MdSurfaceDark
import ru.mesh.expressive.ui.theme.MdSurfaceLight
import ru.mesh.expressive.ui.theme.PillShape
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * 3 варианта атмосферного фона дыма Monet с реакцией на скролл.
 * В KMP commonMain рендерится напрямую через GPU-слои radialGradient (Skia / Android / iOS).
 */
enum class WrappedSmokeVariant(val displayName: String) {
    VELVET_PLUME("1. Бархатный дым"),
    AURORA_VEIL("2. Дымчатые шлейфы"),
    VORTEX_MIST("3. Вихревая дымка")
}

/**
 * Полностью изолирует экран «Итогов года» от пользовательских обоев и полупрозрачности карточек
 * из настроек приложения: принудительно восстанавливает 100% непрозрачные Monet-токены.
 */
@Composable
fun rememberOpaqueWrappedColorScheme(): ColorScheme {
    val cs = MaterialTheme.colorScheme
    val isDark = LocalIsDarkTheme.current
    return remember(cs, isDark) {
        val opaqueSurface = if (cs.surface.alpha < 0.99f) {
            val baseFallback = if (isDark) MdSurfaceDark else MdSurfaceLight
            val containerSample = cs.surfaceContainerLowest.copy(alpha = 1f)
            if (containerSample.red + containerSample.green + containerSample.blue > 0.01f) {
                lerp(baseFallback, containerSample, 0.55f)
            } else {
                baseFallback
            }
        } else {
            cs.surface.copy(alpha = 1f)
        }
        cs.copy(
            background = opaqueSurface,
            surface = opaqueSurface,
            surfaceDim = cs.surfaceDim.copy(alpha = 1f),
            surfaceBright = cs.surfaceBright.copy(alpha = 1f),
            surfaceContainerLowest = cs.surfaceContainerLowest.copy(alpha = 1f),
            surfaceContainerLow = cs.surfaceContainerLow.copy(alpha = 1f),
            surfaceContainer = cs.surfaceContainer.copy(alpha = 1f),
            surfaceContainerHigh = cs.surfaceContainerHigh.copy(alpha = 1f),
            surfaceContainerHighest = cs.surfaceContainerHighest.copy(alpha = 1f),
            surfaceVariant = cs.surfaceVariant.copy(alpha = 1f),
            primaryContainer = cs.primaryContainer.copy(alpha = 1f),
            secondaryContainer = cs.secondaryContainer.copy(alpha = 1f),
            tertiaryContainer = cs.tertiaryContainer.copy(alpha = 1f),
            errorContainer = cs.errorContainer.copy(alpha = 1f)
        )
    }
}

enum class WrappedTonalRole {
    PRIMARY_HERO,
    TERTIARY_STORY,
    SURFACE_EDITORIAL,
    SECONDARY_RHYTHM
}

@Immutable
data class WrappedM3Palette(
    val canvas: Color,
    val onCanvas: Color,
    val onCanvasMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val cardContainer: Color,
    val onCard: Color,
    val innerTileContainer: Color,
    val badgeContainer: Color,
    val onBadge: Color,
    val divider: Color,
    val smokePrimary: Color,
    val smokeSecondary: Color
)

@Composable
fun resolveWrappedM3Palette(role: WrappedTonalRole): WrappedM3Palette {
    val cs: ColorScheme = MaterialTheme.colorScheme
    return when (role) {
        WrappedTonalRole.PRIMARY_HERO -> WrappedM3Palette(
            canvas = cs.surface,
            onCanvas = cs.onSurface,
            onCanvasMuted = cs.onSurfaceVariant,
            accent = cs.primary,
            onAccent = cs.onPrimary,
            cardContainer = cs.primaryContainer,
            onCard = cs.onPrimaryContainer,
            innerTileContainer = cs.surfaceContainerLowest,
            badgeContainer = cs.primary,
            onBadge = cs.onPrimary,
            divider = cs.outlineVariant,
            smokePrimary = cs.primary,
            smokeSecondary = cs.tertiary
        )

        WrappedTonalRole.TERTIARY_STORY -> WrappedM3Palette(
            canvas = cs.surfaceContainerLow,
            onCanvas = cs.onSurface,
            onCanvasMuted = cs.onSurfaceVariant,
            accent = cs.tertiary,
            onAccent = cs.onTertiary,
            cardContainer = cs.tertiaryContainer,
            onCard = cs.onTertiaryContainer,
            innerTileContainer = cs.surfaceContainerLowest,
            badgeContainer = cs.tertiary,
            onBadge = cs.onTertiary,
            divider = cs.outlineVariant,
            smokePrimary = cs.tertiary,
            smokeSecondary = cs.primary
        )

        WrappedTonalRole.SURFACE_EDITORIAL -> WrappedM3Palette(
            canvas = cs.surface,
            onCanvas = cs.onSurface,
            onCanvasMuted = cs.onSurfaceVariant,
            accent = cs.primary,
            onAccent = cs.onPrimary,
            cardContainer = cs.surfaceContainerHigh,
            onCard = cs.onSurface,
            innerTileContainer = cs.surfaceContainerLowest,
            badgeContainer = cs.secondaryContainer,
            onBadge = cs.onSecondaryContainer,
            divider = cs.outlineVariant,
            smokePrimary = cs.secondary,
            smokeSecondary = cs.primary
        )

        WrappedTonalRole.SECONDARY_RHYTHM -> WrappedM3Palette(
            canvas = cs.surfaceContainerLow,
            onCanvas = cs.onSurface,
            onCanvasMuted = cs.onSurfaceVariant,
            accent = cs.secondary,
            onAccent = cs.onSecondary,
            cardContainer = cs.secondaryContainer,
            onCard = cs.onSecondaryContainer,
            innerTileContainer = cs.surfaceContainerLowest,
            badgeContainer = cs.primaryContainer,
            onBadge = cs.onPrimaryContainer,
            divider = cs.outlineVariant,
            smokePrimary = cs.primary,
            smokeSecondary = cs.secondary
        )
    }
}

/**
 * Кроссплатформенный GPU-фон с мягким дымом Monet,
 * реагирующим на вертикальный скролл (`scrollProgressProvider`).
 * Читает состояние строго в Draw-фазе -> 0 рекомпозиций при скролле.
 */
@Composable
fun WrappedM3Backdrop(
    palette: WrappedM3Palette,
    modifier: Modifier = Modifier,
    scrollProgressProvider: () -> Float = { 0f },
    variant: WrappedSmokeVariant = WrappedSmokeVariant.VORTEX_MIST
) {
    val cs = MaterialTheme.colorScheme
    val isDark = LocalIsDarkTheme.current
    val motionEnabled = LocalSpringPhysicsEnabled.current

    val infinite = rememberInfiniteTransition(label = "m3_smoke_time")
    val animTimeState = infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat() * 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 48_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "smoke_t"
    )

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas)
    ) {
        val w = size.width
        val h = size.height
        val maxDim = max(w, h).coerceAtLeast(1f)
        val t = if (motionEnabled) animTimeState.value else 1.2f
        val scroll = scrollProgressProvider()
        val strength = if (isDark) 0.56f else 0.34f

        // Базовый вертикальный перелив
        drawRect(
            brush = Brush.verticalGradient(
                0f to cs.primaryContainer.copy(alpha = strength * 0.65f),
                0.5f to palette.canvas,
                1f to cs.tertiaryContainer.copy(alpha = strength * 0.55f)
            )
        )

        when (variant) {
            WrappedSmokeVariant.VELVET_PLUME -> {
                val c1 = Offset(
                    x = w * (0.28f + 0.16f * sin(t * 0.33f + scroll * 0.45f)),
                    y = h * (0.24f + 0.14f * cos(t * 0.25f + scroll * 0.55f))
                )
                val c2 = Offset(
                    x = w * (0.74f + 0.15f * cos(t * 0.28f - scroll * 0.40f)),
                    y = h * (0.72f + 0.14f * sin(t * 0.31f + scroll * 0.35f))
                )
                val c3 = Offset(
                    x = w * (0.50f + 0.18f * sin(t * 0.22f + scroll * 0.60f)),
                    y = h * (0.48f + 0.12f * sin(t * 0.37f - scroll * 0.30f))
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cs.primaryContainer.copy(alpha = strength * 0.95f), Color.Transparent),
                        center = c1,
                        radius = maxDim * 0.62f
                    ),
                    radius = maxDim * 0.62f,
                    center = c1
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cs.tertiaryContainer.copy(alpha = strength * 0.85f), Color.Transparent),
                        center = c2,
                        radius = maxDim * 0.58f
                    ),
                    radius = maxDim * 0.58f,
                    center = c2
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.smokePrimary.copy(alpha = strength * 0.38f), Color.Transparent),
                        center = c3,
                        radius = maxDim * 0.46f
                    ),
                    radius = maxDim * 0.46f,
                    center = c3
                )
            }

            WrappedSmokeVariant.AURORA_VEIL -> {
                val shift = scroll * 0.5f
                val c1 = Offset(
                    x = w * (0.20f + 0.22f * cos(t * 0.29f + shift)),
                    y = h * (0.18f + 0.12f * sin(t * 0.35f + shift))
                )
                val c2 = Offset(
                    x = w * (0.82f - 0.20f * sin(t * 0.31f - shift * 0.8f)),
                    y = h * (0.52f + 0.16f * cos(t * 0.24f + shift * 0.6f))
                )
                val c3 = Offset(
                    x = w * (0.36f + 0.24f * sin(t * 0.21f + shift * 0.7f)),
                    y = h * (0.84f - 0.12f * cos(t * 0.33f - shift))
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.smokePrimary.copy(alpha = strength * 0.52f), Color.Transparent),
                        center = c1,
                        radius = maxDim * 0.56f
                    ),
                    radius = maxDim * 0.56f,
                    center = c1
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cs.tertiaryContainer.copy(alpha = strength * 0.90f), Color.Transparent),
                        center = c2,
                        radius = maxDim * 0.54f
                    ),
                    radius = maxDim * 0.54f,
                    center = c2
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cs.primaryContainer.copy(alpha = strength * 0.75f), Color.Transparent),
                        center = c3,
                        radius = maxDim * 0.52f
                    ),
                    radius = maxDim * 0.52f,
                    center = c3
                )
            }

            WrappedSmokeVariant.VORTEX_MIST -> {
                val angle = t * 0.28f + scroll * 0.85f
                val orbitX = w * 0.28f
                val orbitY = h * 0.22f
                val c1 = Offset(w * 0.5f + cos(angle) * orbitX, h * 0.42f + sin(angle) * orbitY)
                val c2 = Offset(w * 0.5f - cos(angle + 1.1f) * orbitX, h * 0.60f - sin(angle + 1.1f) * orbitY)
                val c3 = Offset(
                    w * (0.5f + 0.18f * sin(angle * 0.7f)),
                    h * (0.25f + 0.15f * cos(angle * 0.6f))
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cs.primaryContainer.copy(alpha = strength * 0.95f), Color.Transparent),
                        center = c1,
                        radius = maxDim * 0.58f
                    ),
                    radius = maxDim * 0.58f,
                    center = c1
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cs.tertiaryContainer.copy(alpha = strength * 0.88f), Color.Transparent),
                        center = c2,
                        radius = maxDim * 0.56f
                    ),
                    radius = maxDim * 0.56f,
                    center = c2
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.smokePrimary.copy(alpha = strength * 0.34f), Color.Transparent),
                        center = c3,
                        radius = maxDim * 0.42f
                    ),
                    radius = maxDim * 0.42f,
                    center = c3
                )
            }
        }
    }
}

/**
 * Волнистый M3 Expressive индикатор прогресса загрузки.
 */
@Composable
fun M3WavyLinearProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest
) {
    val motionEnabled = LocalSpringPhysicsEnabled.current
    val infinite = rememberInfiniteTransition(label = "m3_wavy_progress")
    val waveShift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_shift"
    )
    val phase = if (motionEnabled) waveShift else 0f

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(16.dp)
    ) {
        val cy = size.height / 2f
        val strokePx = 4.dp.toPx()
        val activeWidth = size.width * progress.coerceIn(0.04f, 1f)

        drawLine(
            color = trackColor,
            start = Offset(0f, cy),
            end = Offset(size.width, cy),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )

        val path = Path()
        val amp = if (motionEnabled) 3.5.dp.toPx() else 0f
        val wavelength = 28.dp.toPx()
        val steps = (activeWidth / 3f).toInt().coerceAtLeast(8)
        for (i in 0..steps) {
            val x = (i.toFloat() / steps) * activeWidth
            val y = cy + sin((x / wavelength) * 2f * PI.toFloat() - phase) * amp
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = indicatorColor,
            style = Stroke(width = strokePx, cap = StrokeCap.Round)
        )
    }
}

/**
 * Кнопка входа в «Итоги года» на главном экране — справа от приветствия.
 */
@Composable
fun YearWrappedEntryChip(
    year: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = PillShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = modifier
            .heightIn(min = 34.dp)
            .expressiveBounceClick(scaleDown = 0.94f, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = "Итоги $year",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = "$year",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onPrimary,
                maxLines = 1
            )
        }
    }
}
