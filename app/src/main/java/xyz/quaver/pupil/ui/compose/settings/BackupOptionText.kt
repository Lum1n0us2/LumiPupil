package xyz.quaver.pupil.ui.compose.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.FullBackup
import xyz.quaver.pupil.util.ListStyle
import xyz.quaver.pupil.util.MultipageOrder
import xyz.quaver.pupil.util.NightMode
import xyz.quaver.pupil.util.ReadProgress
import xyz.quaver.pupil.util.ReaderLayout
import xyz.quaver.pupil.util.ReaderOrientation
import xyz.quaver.pupil.util.ReaderOverride
import xyz.quaver.pupil.util.optionValue
import kotlin.math.roundToInt

internal fun optionLabel(key: String): Int = when (key) {
    "beta" -> R.string.settings_beta
    "perPage" -> R.string.settings_galleries_per_page
    "simplifiedSearch" -> R.string.settings_simplified_search_title
    "japaneseTitles" -> R.string.settings_japanese_titles_title
    "tapSides" -> R.string.settings_tap_sides_title
    "readerLayout" -> R.string.reader_option_layout
    "readerOrientation" -> R.string.reader_option_orientation
    "readerReverse" -> R.string.reader_option_reverse
    "readerDirectionFromFirstTap" -> R.string.reader_option_direction_from_first_tap
    "readerPagedOnTap" -> R.string.reader_option_paged_on_tap
    "readerPresetsIntroduced" -> R.string.preview_presets
    "readerPaperTurn" -> R.string.reader_option_paper_turn
    "readerSnap" -> R.string.reader_option_snap
    "readerPadding" -> R.string.reader_option_padding
    "multipagePortrait" -> R.string.settings_multipage_portrait_title
    "multipageFit" -> R.string.settings_multipage_fit
    "multipageOrder" -> R.string.settings_multipage_order
    "multipageCover" -> R.string.reader_option_cover
    "volumePageTurn" -> R.string.settings_volume_page_turn_title
    "downloadFolderName" -> R.string.settings_download_folder_name
    "downloadArchive" -> R.string.settings_download_archive
    "cacheLimitGigabytes" -> R.string.settings_cache_limit
    "maxConcurrentDownload" -> R.string.settings_max_concurrent_download
    "tagTranslation" -> R.string.settings_tag_translation
    "nightMode" -> R.string.settings_dark_mode_title
    "listStyle" -> R.string.preview_list
    "defaultQuery" -> R.string.settings_default_query
    "webtoonSeconds" -> R.string.preview_webtoon_speed
    else -> error("Unknown portable option")
}

@Composable
internal fun optionText(data: FullBackup, key: String): String {
    val value = data.optionValue(key)
    val label = when (value) {
        NightMode.ON -> R.string.settings_dark_mode_on
        NightMode.OFF -> R.string.settings_dark_mode_off
        NightMode.SYSTEM -> R.string.settings_dark_mode_system
        ListStyle.GRID -> R.string.main_menu_grid
        ListStyle.THIN -> R.string.main_menu_thin
        ListStyle.DETAILED -> R.string.main_menu_detailed
        is Int -> return pluralStringResource(R.plurals.webtoon_scroll_seconds, value, value)
        is JsonPrimitive -> {
            val raw = value.content
            when (key) {
                "downloadFolderName", "tagTranslation" -> return raw.ifEmpty { "—" }
                "cacheLimitGigabytes" -> return cacheLimitText(value.int)
                "maxConcurrentDownload" -> return downloadLimitText(value.int)
            }
            when (raw) {
                "true" -> R.string.settings_dark_mode_on
                "false" -> R.string.settings_dark_mode_off
                "single" -> R.string.reader_option_layout_single
                "double" -> R.string.reader_option_layout_double
                "auto" -> if (key == "multipageOrder") R.string.settings_multipage_order_auto
                    else R.string.reader_option_layout_auto
                "horizontal" -> R.string.reader_option_horizontal
                "vertical" -> R.string.reader_option_vertical
                "screen" -> R.string.settings_multipage_fit_screen
                "fill" -> R.string.settings_multipage_fit_fill
                "ltr" -> R.string.settings_multipage_order_ltr
                "rtl" -> R.string.settings_multipage_order_rtl
                else -> return raw
            }
        }
        else -> return data.defaultQuery.joinToString(" ").ifEmpty { "—" }
    }
    return stringResource(label)
}

@Composable
internal fun readerText(value: ReaderOverride?): String {
    if (value == null) return "—"
    val orientation = if (value.readerOrientation == ReaderOrientation.VERTICAL)
        R.string.reader_option_vertical else R.string.reader_option_horizontal
    val layout = when (value.readerLayout) {
        ReaderLayout.SINGLE -> R.string.reader_option_layout_single
        ReaderLayout.DOUBLE -> R.string.reader_option_layout_double
        ReaderLayout.AUTO -> R.string.reader_option_layout_auto
    }
    val order = when (value.multipageOrder) {
        MultipageOrder.AUTO -> R.string.settings_multipage_order_auto
        MultipageOrder.LTR -> R.string.settings_multipage_order_ltr
        MultipageOrder.RTL -> R.string.settings_multipage_order_rtl
    }
    return listOfNotNull(
        stringResource(orientation), stringResource(layout), stringResource(order),
        if (value.readerReverse) stringResource(R.string.reader_option_reverse) else null,
        if (value.readerDirectionFromFirstTap) stringResource(R.string.reader_option_direction_from_first_tap) else null,
        if (value.readerPagedOnTap) stringResource(R.string.reader_option_paged_on_tap) else null,
        if (value.readerPaperTurn) stringResource(R.string.reader_option_paper_turn) else null,
        if (value.readerSnap) stringResource(R.string.reader_option_snap) else null,
        if (value.readerPadding) stringResource(R.string.reader_option_padding) else null,
        if (value.multipageCover) stringResource(R.string.reader_option_cover) else null,
        pluralStringResource(R.plurals.webtoon_scroll_seconds, value.scrollSeconds, value.scrollSeconds),
    ).joinToString(" · ")
}

@Composable
internal fun progressText(progress: ReadProgress?): String {
    if (progress == null) return "—"
    val position = if (progress.pageCount == 0) null else stringResource(
        R.string.preview_position, progress.page, progress.pageCount, progress.lastPage,
    )
    return listOfNotNull(
        position, progress.verticalOffset?.let { "${(it * 100).roundToInt()}%" },
        if (progress.manuallyFinished) stringResource(R.string.preview_finished) else null,
    ).joinToString(" · ")
}
