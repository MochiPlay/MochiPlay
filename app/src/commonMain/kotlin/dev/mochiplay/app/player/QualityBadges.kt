package dev.mochiplay.app.player

import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mochiplay.app.Glyph
import ui.feice.mochi.theme.MochiDefaults
import dev.mochiplay.app.PanelHeader
import dev.mochiplay.i18n.*
import dev.mochiplay.app.resources.Res as ArtRes
import dev.mochiplay.app.resources.ic_disclosure_dolby
import dev.mochiplay.app.resources.ic_disclosure_lossless
import dev.mochiplay.app.resources.ic_nowplaying_dolby_atmos
import dev.mochiplay.app.resources.ic_nowplaying_dolby_audio
import dev.mochiplay.app.resources.ic_nowplaying_lossless
import dev.mochiplay.app.resources.ic_product_header_dolby_atmos_horizontal
import dev.mochiplay.app.resources.ic_product_header_dolby_atmos_wide
import dev.mochiplay.app.resources.ic_product_header_dolby_audio_horizontal
import dev.mochiplay.app.resources.ic_product_header_dolby_audio_wide
import dev.mochiplay.app.resources.ic_product_header_lossless
import dev.mochiplay.app.resources.ic_product_header_lossless_wide
import dev.mochiplay.app.resources.songcredits_lossless
import org.jetbrains.compose.resources.painterResource
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetPresentation
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme

/** Placement tunes optical size, font weight, border presence, and contrast. */
enum class BadgePlacement {
    INLINE_PLAYER,
    ALBUM_HEADER,
    CREDITS,
    SHEET_HERO
}

/** Normalized badge descriptors derived strictly from confirmed metadata. */
sealed interface QualityBadgeKind {
    data object Lossless : QualityBadgeKind
    data object HiResLossless : QualityBadgeKind
    data object DolbyAtmos : QualityBadgeKind
    data object DolbyAudio : QualityBadgeKind
    data object Surround : QualityBadgeKind
    data object DigitalMaster : QualityBadgeKind
}

// Apple Music 7.1.0 has distinct artwork and optical insets for each placement.
@Composable
fun LosslessWaveformIcon(
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    height: Dp = 9.dp,
    placement: BadgePlacement = BadgePlacement.INLINE_PLAYER
) {
    val asset = when (placement) {
        BadgePlacement.INLINE_PLAYER -> ArtRes.drawable.ic_nowplaying_lossless
        BadgePlacement.CREDITS -> ArtRes.drawable.songcredits_lossless
        BadgePlacement.SHEET_HERO -> ArtRes.drawable.ic_disclosure_lossless
        BadgePlacement.ALBUM_HEADER -> {
            val width = LocalWindowInfo.current.containerSize.width
            if (with(LocalDensity.current) { width >= 600.dp.roundToPx() }) ArtRes.drawable.ic_product_header_lossless_wide
            else ArtRes.drawable.ic_product_header_lossless
        }
    }
    val painter = painterResource(asset)
    val scale = when (placement) {
        BadgePlacement.INLINE_PLAYER -> Modifier.size(height * (14f / 9f), height)
        BadgePlacement.SHEET_HERO -> Modifier.size(height * (85f / 52f), height)
        else -> Modifier // product and credits artwork has built-in padding
    }
    Image(painter, null, modifier.then(scale),
        colorFilter = if (placement == BadgePlacement.CREDITS) null else ColorFilter.tint(color))
}

@Composable
fun DolbyBadgeIcon(
    atmos: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    height: Dp = 12.dp,
    placement: BadgePlacement = BadgePlacement.INLINE_PLAYER
) {
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width >= 600.dp.roundToPx() }
    val (asset, ratio) = when (placement) {
        BadgePlacement.SHEET_HERO -> ArtRes.drawable.ic_disclosure_dolby to (85f / 52f)
        BadgePlacement.INLINE_PLAYER -> if (atmos) {
            ArtRes.drawable.ic_nowplaying_dolby_atmos to (83f / 15f)
        } else {
            ArtRes.drawable.ic_nowplaying_dolby_audio to (78f / 15f)
        }
        BadgePlacement.ALBUM_HEADER, BadgePlacement.CREDITS -> if (atmos) {
            if (wide) ArtRes.drawable.ic_product_header_dolby_atmos_wide to (96f / 18f)
            else ArtRes.drawable.ic_product_header_dolby_atmos_horizontal to (81f / 15f)
        } else {
            if (wide) ArtRes.drawable.ic_product_header_dolby_audio_wide to (81f / 13f)
            else ArtRes.drawable.ic_product_header_dolby_audio_horizontal to (72f / 13f)
        }
    }
    Image(
        painter = painterResource(asset),
        contentDescription = null,
        modifier = modifier.size(height * ratio, height),
        colorFilter = ColorFilter.tint(color)
    )
}

/**
 * Resolves the single primary badge for the active playback stream.
 * Strict rule: never infer lossless from sampleRate alone and never fall back to catalog variants.
 */
fun resolveInlinePlayerBadge(format: AudioFormat?): QualityBadgeKind? {
    if (format == null) return null
    return when {
        format.spatial == Spatial.ATMOS -> QualityBadgeKind.DolbyAtmos
        format.spatial == Spatial.DOLBY_AUDIO -> QualityBadgeKind.DolbyAudio
        format.quality == Quality.HI_RES -> QualityBadgeKind.HiResLossless
        format.quality == Quality.LOSSLESS -> QualityBadgeKind.Lossless
        format.spatial == Spatial.SURROUND -> QualityBadgeKind.Surround
        format.digitalMaster == true -> QualityBadgeKind.DigitalMaster
        else -> null
    }
}

/** Resolves all confirmed catalog-level badges for album/detail headers without duplicates. */
fun resolveCatalogBadges(variants: List<AudioVariant>): List<QualityBadgeKind> {
    if (variants.isEmpty()) return emptyList()
    val result = mutableListOf<QualityBadgeKind>()
    if (variants.any { it.format.spatial == Spatial.ATMOS }) result.add(QualityBadgeKind.DolbyAtmos)
    else if (variants.any { it.format.spatial == Spatial.DOLBY_AUDIO }) result.add(QualityBadgeKind.DolbyAudio)
    else if (variants.any { it.format.spatial == Spatial.SURROUND }) result.add(QualityBadgeKind.Surround)

    if (variants.any { it.format.quality == Quality.HI_RES }) result.add(QualityBadgeKind.HiResLossless)
    else if (variants.any { it.format.quality == Quality.LOSSLESS }) result.add(QualityBadgeKind.Lossless)

    if (variants.any { it.format.digitalMaster == true }) result.add(QualityBadgeKind.DigitalMaster)
    return result
}

fun QualityBadgeKind.displayLabel(): String = when (this) {
    QualityBadgeKind.Lossless -> Quality.LOSSLESS.label
    QualityBadgeKind.HiResLossless -> Quality.HI_RES.label
    QualityBadgeKind.DolbyAtmos -> Spatial.ATMOS.label
    QualityBadgeKind.DolbyAudio -> Spatial.DOLBY_AUDIO.label
    QualityBadgeKind.Surround -> Spatial.SURROUND.label
    QualityBadgeKind.DigitalMaster -> text(Res.string.player_digital_master)
}

fun QualityBadgeKind.accessibilityText(): String = when (this) {
    QualityBadgeKind.Lossless -> text(Res.string.player_badge_a11y_lossless)
    QualityBadgeKind.HiResLossless -> text(Res.string.player_badge_a11y_hi_res)
    QualityBadgeKind.DolbyAtmos -> text(Res.string.player_badge_a11y_atmos)
    QualityBadgeKind.DolbyAudio -> text(Res.string.player_badge_a11y_dolby_audio)
    QualityBadgeKind.Surround -> text(Res.string.player_badge_a11y_surround)
    QualityBadgeKind.DigitalMaster -> text(Res.string.player_badge_a11y_master)
}

@Composable
fun QualityBadge(
    kind: QualityBadgeKind,
    placement: BadgePlacement = BadgePlacement.INLINE_PLAYER,
    modifier: Modifier = Modifier,
    contentColor: Color = Color.White.copy(alpha = if (placement == BadgePlacement.INLINE_PLAYER) 0.62f else 0.9f),
    borderColor: Color? = if (placement == BadgePlacement.ALBUM_HEADER) {
        contentColor.copy(alpha = 0.28f)
    } else null,
    surfaceColor: Color = if (placement == BadgePlacement.ALBUM_HEADER) {
        contentColor.copy(alpha = 0.08f)
    } else Color.Transparent,
    streamFormat: AudioFormat? = null,
    onClick: (() -> Unit)? = null
) {
    val iconHeight: Dp
    val fontSize: TextUnit
    val fontWeight: FontWeight
    val letterSpacing: TextUnit
    val hPad: Dp
    val vPad: Dp
    when (placement) {
        BadgePlacement.INLINE_PLAYER -> {
            iconHeight = 9.dp
            fontSize = 11.5.sp
            fontWeight = FontWeight.Medium
            letterSpacing = 0.1.sp
            hPad = 6.dp
            vPad = 2.dp
        }
        BadgePlacement.ALBUM_HEADER -> {
            iconHeight = 10.dp
            fontSize = 11.sp
            fontWeight = FontWeight.SemiBold
            letterSpacing = 0.15.sp
            hPad = 6.dp
            vPad = 2.5.dp
        }
        BadgePlacement.CREDITS -> {
            iconHeight = 11.dp
            fontSize = 12.sp
            fontWeight = FontWeight.Medium
            letterSpacing = 0.1.sp
            hPad = 7.dp
            vPad = 3.dp
        }
        BadgePlacement.SHEET_HERO -> {
            iconHeight = 18.dp
            fontSize = 20.sp
            fontWeight = FontWeight.Bold
            letterSpacing = (-0.2).sp
            hPad = 0.dp
            vPad = 0.dp
        }
    }

    val lossless = kind == QualityBadgeKind.Lossless || kind == QualityBadgeKind.HiResLossless
    val resolution = if (lossless && placement == BadgePlacement.INLINE_PLAYER) streamFormat?.resolution() else null
    val label = listOfNotNull(kind.displayLabel(), resolution).joinToString(" · ")
    val shape = RoundedCornerShape(4.dp)
    val clickMod = if (onClick != null) {
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = if (placement == BadgePlacement.INLINE_PLAYER) 32.dp else 40.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = listOfNotNull(kind.accessibilityText(), resolution).joinToString(", ")
            }
    } else {
        Modifier.clearAndSetSemantics { contentDescription = label }
    }

    val isDolbyBadge = kind == QualityBadgeKind.DolbyAtmos || kind == QualityBadgeKind.DolbyAudio
    val effectiveHPad = if (isDolbyBadge && placement == BadgePlacement.INLINE_PLAYER) 2.dp else hPad
    val boxMod = modifier
        .then(clickMod)
        .let { m ->
            if (surfaceColor != Color.Transparent) m.background(surfaceColor, shape) else m
        }
        .padding(horizontal = effectiveHPad, vertical = vPad)

    val innerContent: @Composable () -> Unit = {
        val isDolby = isDolbyBadge
        val atmos = kind == QualityBadgeKind.DolbyAtmos
        if (isDolby && placement != BadgePlacement.SHEET_HERO) {
            val dolbyHeight = when (placement) {
                BadgePlacement.INLINE_PLAYER -> 14.5.dp
                BadgePlacement.ALBUM_HEADER -> 15.dp
                BadgePlacement.CREDITS -> 15.dp
                BadgePlacement.SHEET_HERO -> 18.dp
            }
            DolbyBadgeIcon(atmos = atmos, color = contentColor, height = dolbyHeight, placement = placement)
        } else Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (placement == BadgePlacement.SHEET_HERO) 10.dp else 4.dp)
        ) {
            when (kind) {
                QualityBadgeKind.Lossless, QualityBadgeKind.HiResLossless -> {
                    LosslessWaveformIcon(color = contentColor, height = iconHeight, placement = placement)
                }
                QualityBadgeKind.DolbyAtmos, QualityBadgeKind.DolbyAudio -> {
                    DolbyBadgeIcon(atmos = atmos, color = contentColor, height = iconHeight, placement = BadgePlacement.SHEET_HERO)
                }
                QualityBadgeKind.Surround -> {
                    Glyph("audio-lines", tint = contentColor, size = iconHeight + 2.dp)
                }
                QualityBadgeKind.DigitalMaster -> {
                    Text(
                        text = "M",
                        color = contentColor,
                        style = MochiTheme.textStyles.footnote.copy(
                            fontSize = fontSize * 0.92f,
                            lineHeight = fontSize * 1.2f,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.sp
                        )
                    )
                }
            }
            Text(
                text = label,
                color = contentColor,
                style = MochiTheme.textStyles.footnote.copy(
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.2f,
                    fontWeight = if (isDolby) FontWeight.SemiBold else fontWeight,
                    letterSpacing = if (isDolby) 0.25.sp else letterSpacing
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    if (borderColor != null && placement != BadgePlacement.INLINE_PLAYER && placement != BadgePlacement.SHEET_HERO) {
        MochiSurface(
            modifier = modifier.then(clickMod).border(0.6.dp, borderColor, shape),
            shape = shape,
            color = surfaceColor
        ) {
            Box(
                modifier = Modifier.padding(horizontal = hPad, vertical = vPad),
                contentAlignment = Alignment.Center
            ) {
                innerContent()
            }
        }
    } else {
        Box(modifier = boxMod, contentAlignment = Alignment.Center) {
            innerContent()
        }
    }
}

/** Public contract badge entry point adapting an [AudioFormat] directly. */
@Composable
fun QualityBadge(
    format: AudioFormat,
    modifier: Modifier = Modifier
) {
    val kind = resolveInlinePlayerBadge(format) ?: return
    val tint = LocalContentColor.current.copy(alpha = 0.85f)
    QualityBadge(
        kind = kind,
        placement = BadgePlacement.ALBUM_HEADER,
        contentColor = tint,
        modifier = modifier
    )
}

/** Convenience wrapper rendered centered beneath the Now Playing progress slider. */
@Composable
fun PlayerInlineQualityBadge(
    format: AudioFormat?,
    modifier: Modifier = Modifier,
    contentColor: Color = Color.White.copy(alpha = 0.6f),
    onClick: (() -> Unit)? = null
) {
    val kind = resolveInlinePlayerBadge(format)
    if (kind == null) {
        // Keep the same route back to the selector after switching to a lossy stream.
        val codec = format?.codec?.takeIf { it.isNotBlank() }?.uppercase() ?: format?.quality?.label
        val detail = formatBitrateKbps(format?.bitrate) ?: formatSampleRate(format?.sampleRate)
        val label = listOfNotNull(codec, detail).joinToString(" · ").ifEmpty {
            if (onClick == null) return
            text(Res.string.settings_quality)
        }
        val target = if (onClick == null) modifier else modifier.sizeIn(minWidth = 48.dp, minHeight = 32.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Button, onClickLabel = text(Res.string.player_quality_details_title), onClick = onClick)
        Box(target.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
            Text(label, color = contentColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MochiTheme.textStyles.footnote.copy(fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium))
        }
        return
    }
    QualityBadge(
        kind = kind,
        placement = BadgePlacement.INLINE_PLAYER,
        modifier = modifier,
        contentColor = contentColor,
        streamFormat = format,
        onClick = onClick
    )
}

/** Row of catalog-available quality badges for album/track headers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlbumQualityBadges(
    variants: List<AudioVariant>,
    modifier: Modifier = Modifier,
    contentColor: Color = Color.White.copy(alpha = 0.85f),
    onBadgeClick: ((QualityBadgeKind) -> Unit)? = null
) {
    val badges = remember(variants) { resolveCatalogBadges(variants) }
    if (badges.isEmpty()) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        badges.forEach { kind ->
            QualityBadge(
                kind = kind,
                placement = BadgePlacement.ALBUM_HEADER,
                contentColor = contentColor,
                onClick = onBadgeClick?.let { cb -> { cb(kind) } }
            )
        }
    }
}

/** Formats sample rate honestly (e.g., 44100 -> "44.1 kHz", 48000 -> "48 kHz"). */
fun formatSampleRate(hz: Int?): String? {
    if (hz == null || hz <= 0) return null
    if (hz % 1000 == 0) return "${hz / 1000} kHz"
    val fraction = (hz % 1000).toString().padStart(3, '0').trimEnd('0')
    return "${hz / 1000}.$fraction kHz"
}

fun formatChannelLayout(channels: Int?): String? = when (channels) {
    null -> null
    1 -> text(Res.string.player_channel_mono)
    2 -> Spatial.STEREO.label
    6 -> text(Res.string.player_channel_5_1)
    8 -> text(Res.string.player_channel_7_1)
    else -> text(Res.string.player_channel_n, channels)
}

fun formatBitrateKbps(bitrate: Int?): String? {
    if (bitrate == null || bitrate <= 0) return null
    val kbps = if (bitrate >= 10_000) bitrate / 1000 else bitrate
    return "$kbps kbps"
}

fun formatFileSize(bytes: Long?): String? {
    if (bytes == null || bytes <= 0L) return null
    val mb = bytes / (1024.0 * 1024.0)
    val amount = if (mb >= 10.0) mb.toInt().toString() else {
        val tenths = (mb * 10.0).toInt().coerceAtLeast(1)
        "${tenths / 10}.${tenths % 10}"
    }
    return text(Res.string.offline_megabytes, amount)
}

private fun AudioFormat.resolution(): String? = listOfNotNull(
    bitDepth?.takeIf { it > 0 }?.let { text(Res.string.player_bit_depth_value, it) },
    formatSampleRate(sampleRate)
).joinToString(" / ").ifEmpty { null }
fun AudioFormat.summaryLine(): String {
    val parts = mutableListOf<String>()
    resolution()?.let(parts::add)
    codec?.takeIf { it.isNotBlank() }?.let { parts.add(it.uppercase()) }
    formatBitrateKbps(bitrate)?.let(parts::add)
    formatChannelLayout(channels)?.let(parts::add)
    return if (parts.isEmpty()) text(Res.string.player_spec_not_reported_tech) else parts.joinToString(" · ")
}

@Composable
internal fun OutputPathRows(
    stream: AudioFormat?, output: AudioFormat?, floating: Boolean?, error: String?,
    decoded: AudioFormat?, decodedFloat: Boolean?, colors: MochiListColors = MochiListDefaults.colors()
) {
    fun AudioFormat.pcmLabel(isFloat: Boolean?) = if (isFloat == true) {
        copy(codec = "PCM ${text(Res.string.output_float)}").summaryLine()
    } else summaryLine()
    if (decoded != null) MochiListRow(text(Res.string.output_decoded), colors = colors,
        subtitle = decoded.pcmLabel(decodedFloat))
    MochiListRow(text(Res.string.player_quality_row_output_format), colors = colors,
        subtitle = output?.pcmLabel(floating) ?: error ?: text(Res.string.player_spec_not_reported))
    val from = formatSampleRate(stream?.sampleRate) ?: return
    val to = formatSampleRate(output?.sampleRate) ?: return
    if (stream?.sampleRate == output?.sampleRate) {
        MochiListRow(text(Res.string.player_quality_row_sample_rate), value = text(Res.string.output_matched), colors = colors)
    } else {
        MochiListRow(text(Res.string.output_resampled), value = "$from → $to", colors = colors)
    }
}
/**
 * Detailed quality sheet separating actual stream, device output, and catalog-available variants.
 * Never fabricates unknown fields and clearly notes Bluetooth / system-mix limitations.
 */
@Composable
fun QualityInfoContent(
    trackTitle: String,
    streamFormat: AudioFormat?,
    outputFormat: AudioFormat?,
    routeLabel: String?,
    variants: List<AudioVariant>,
    modifier: Modifier = Modifier,
    darkSurface: Boolean = true,
    onSelectVariant: ((AudioVariant) -> Unit)? = null,
    selectedVariantId: String? = null,
    outputFloat: Boolean? = null,
    decoded: AudioFormat? = null, decodedFloat: Boolean? = null,
    outputError: String? = null
) {
    val scheme = MochiTheme.colorScheme
    val primaryColor = scheme.onSurface
    val secondaryColor = scheme.onSurfaceVariant.copy(alpha = scheme.onSurfaceVariant.alpha.coerceAtLeast(.74f))
    val cardColor = MochiDefaults.groupedContainer()
    val dividerColor = scheme.onSurface.copy(alpha = if (darkSurface) 0.14f else 0.10f)

    val streamBadge = resolveInlinePlayerBadge(streamFormat)
    val catalogBadges = remember(variants) { resolveCatalogBadges(variants) }
    val streamIsLossless = streamFormat?.quality == Quality.LOSSLESS || streamFormat?.quality == Quality.HI_RES
    val catalogHasLossless = catalogBadges.any { it is QualityBadgeKind.Lossless || it is QualityBadgeKind.HiResLossless }

    val listColors = MochiListDefaults.colors(
        container = cardColor,
        content = primaryColor,
        secondary = secondaryColor,
        divider = dividerColor,
        highlight = primaryColor.copy(alpha = 0.10f)
    )
    MochiSheetContent(modifier = modifier) {
        // Hero header
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (streamBadge != null) {
                QualityBadge(
                    kind = streamBadge,
                    placement = BadgePlacement.SHEET_HERO,
                    contentColor = primaryColor
                )
            } else if (streamFormat?.quality != null) {
                Text(
                    text = streamFormat.quality?.label.orEmpty(),
                    color = primaryColor,
                    style = MochiTheme.textStyles.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold)
                )
            }
            Text(
                text = trackTitle,
                color = if (streamFormat?.quality == null && streamBadge == null) primaryColor else secondaryColor,
                style = MochiTheme.textStyles.subhead.copy(fontSize = 14.sp, lineHeight = 19.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Honest mismatch/explanation banner
        val note = when {
            streamFormat == null && catalogHasLossless ->
                text(Res.string.player_quality_note_unreported_catalog_lossless)
            streamFormat == null ->
                text(Res.string.player_quality_note_unreported)
            !streamIsLossless && catalogHasLossless ->
                text(
                    Res.string.player_quality_note_mismatch,
                    streamFormat.quality?.label ?: text(Res.string.player_quality_standard)
                )
            streamIsLossless && outputFormat == null ->
                text(Res.string.player_quality_note_output_unknown)
            streamIsLossless && outputFormat != null -> text(Res.string.output_boundary)
            else -> null
        }
        if (note != null) {
            MochiSurface(
                shape = RoundedCornerShape(12.dp),
                color = cardColor
            ) {
                Text(
                    text = note,
                    color = secondaryColor,
                    style = MochiTheme.textStyles.footnote.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Actual Stream section
        val notReported = text(Res.string.player_spec_not_reported)
        MochiListSection(header = text(Res.string.player_quality_section_stream), colors = listColors) {
            MochiListRow(title = text(Res.string.player_quality_row_tier), value = streamFormat?.quality?.label ?: notReported, colors = listColors)
            MochiListRow(title = text(Res.string.player_quality_row_codec), value = streamFormat?.codec?.uppercase() ?: notReported, colors = listColors)
            MochiListRow(title = text(Res.string.player_quality_row_sample_rate), value = formatSampleRate(streamFormat?.sampleRate) ?: notReported, colors = listColors)
            MochiListRow(title = text(Res.string.player_quality_row_bit_depth), value = streamFormat?.bitDepth?.takeIf { it > 0 }?.let { text(Res.string.player_bit_depth_value, it) } ?: notReported, colors = listColors)
            MochiListRow(title = text(Res.string.player_quality_row_bitrate), value = formatBitrateKbps(streamFormat?.bitrate) ?: notReported, colors = listColors)
            MochiListRow(title = text(Res.string.player_quality_row_channels), value = streamFormat?.spatial?.label ?: formatChannelLayout(streamFormat?.channels) ?: notReported, colors = listColors)
            if (streamFormat?.digitalMaster == true) {
                MochiListRow(title = text(Res.string.player_quality_row_master), value = text(Res.string.player_digital_master), colors = listColors)
            }
        }

        MochiListSection(header = text(Res.string.player_quality_section_output), colors = listColors) {
            MochiListRow(
                title = text(Res.string.player_quality_row_route),
                subtitle = routeLabel?.takeIf { it.isNotBlank() } ?: notReported,
                colors = listColors
            )
            OutputPathRows(streamFormat, outputFormat, outputFloat, outputError, decoded, decodedFloat, listColors)
        }

        if (variants.isNotEmpty()) {
            MochiListSection(header = text(Res.string.player_quality_section_variants), colors = listColors) {
                variants.forEach { variant ->
                    val title = variant.label?.takeIf { it.isNotBlank() }
                        ?: variant.format.spatial?.takeIf { it == Spatial.ATMOS || it == Spatial.DOLBY_AUDIO }?.label
                        ?: variant.format.quality?.label
                        ?: variant.format.spatial?.takeIf { it != Spatial.STEREO }?.label
                        ?: text(Res.string.player_quality_standard_variant)
                    val tags = buildList {
                        add(variant.format.summaryLine())
                        if (variant.offline) add(text(Res.string.player_quality_offline_available))
                        formatFileSize(variant.bytes)?.let(::add)
                    }
                    val selected = variant.id == selectedVariantId
                    MochiListRow(
                        title = title,
                        subtitle = tags.joinToString(" · "),
                        checked = selected,
                        selected = selected.takeIf { selectedVariantId != null },
                        onClick = if (onSelectVariant != null && variant.stream) {
                            { onSelectVariant(variant) }
                        } else null,
                        colors = listColors
                    )
                }
            }
        }
    }
}

/** Adaptive quality sheet; keep its composition alive until the native dismissal animation completes. */
@Composable
fun QualityInfoModalSheet(
    trackTitle: String,
    streamFormat: AudioFormat?,
    outputFormat: AudioFormat?,
    routeLabel: String?,
    variants: List<AudioVariant>,
    onDismiss: () -> Unit,
    containerColor: Color = MochiDefaults.sheetBackground(),
    darkSurface: Boolean = true,
    onSelectVariant: ((AudioVariant) -> Unit)? = null,
    selectedVariantId: String? = null,
    outputFloat: Boolean? = null,
    decoded: AudioFormat? = null, decodedFloat: Boolean? = null,
    outputError: String? = null
) {
    val sheetState = rememberMochiSheetState(detents = listOf(MochiSheetDetent.Large))
    LaunchedEffect(sheetState) { sheetState.show() }
    MochiSheet(
        state = sheetState,
        presentation = MochiSheetPresentation.Adaptive,
        centeredMaxHeight = with(LocalDensity.current) {
            (LocalWindowInfo.current.containerSize.height.toDp() - 128.dp).coerceIn(280.dp, 680.dp)
        },
        color = containerColor,
        onDismiss = onDismiss
    ) {
        PanelHeader(text(Res.string.player_quality_details_title), sheetState::hide)
        QualityInfoContent(
            trackTitle = trackTitle,
            streamFormat = streamFormat,
            outputFormat = outputFormat,
            decoded = decoded, decodedFloat = decodedFloat,
            outputFloat = outputFloat,
            outputError = outputError,
            routeLabel = routeLabel,
            variants = variants,
            darkSurface = darkSurface,
            onSelectVariant = onSelectVariant?.let { select ->
                { variant ->
                    select(variant)
                    sheetState.hide()
                }
            },
            selectedVariantId = selectedVariantId
        )
    }
}
