/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.ui.compose.reader

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListPrefetchScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.hitomi.displayTitle
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.ui.compose.FastScroller
import xyz.quaver.pupil.ui.compose.GalleryDownload
import xyz.quaver.pupil.ui.compose.RemoveDownloadDialog
import xyz.quaver.pupil.ui.compose.ScreenDirection
import xyz.quaver.pupil.ui.compose.VolumePageTurnHandler
import xyz.quaver.pupil.ui.compose.canVerify
import xyz.quaver.pupil.ui.compose.rememberDownloadPermission
import xyz.quaver.pupil.ui.compose.rememberGalleryDownload
import xyz.quaver.pupil.ui.compose.rememberSaveAction
import xyz.quaver.pupil.ui.viewmodel.ReaderViewModel
import xyz.quaver.pupil.ui.viewmodel.usesWebtoonPosition
import xyz.quaver.pupil.util.MultipageFit
import xyz.quaver.pupil.util.MultipageOrder
import xyz.quaver.pupil.util.PageImage
import xyz.quaver.pupil.util.Preferences
import xyz.quaver.pupil.util.readerOverrides
import xyz.quaver.pupil.util.ReaderLayout
import xyz.quaver.pupil.util.ReaderOrientation
import xyz.quaver.pupil.util.buildSpreads
import xyz.quaver.pupil.util.copyImage
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.ImageProgress
import xyz.quaver.pupil.util.downloader.message
import xyz.quaver.pupil.util.shareGallery
import xyz.quaver.pupil.util.shareImage
import kotlin.math.roundToInt

private const val PAGE_TURN_INTERVAL_KEY = "reader_timer_interval"
private const val MAX_PAGE_TURN_INTERVAL = 60
private const val DEFAULT_PAGE_TURN_INTERVAL = 5

private const val MULTIPAGE_PORTRAIT_MIN_WIDTH_DP = 600

private const val SAVED_PAGE_MIME_TYPE = "image/*"

private val CHROME_TAP_REGION = 1 / 3f..2 / 3f

/** How long the bars the reader opens itself stay, if they go unused. */
private const val CHROME_LINGER = 5000L

private val SpreadSpacing = 8.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReaderScreen(model: ReaderViewModel) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()

    val galleryID = model.galleryID
    val settings = readerOverrides.effective(galleryID)
    val galleryInfo = model.galleryInfo

    val multipage = when (settings.readerLayout) {
        ReaderLayout.SINGLE -> false
        ReaderLayout.DOUBLE -> true
        ReaderLayout.AUTO ->
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
                settings.multipagePortrait && configuration.screenWidthDp >= MULTIPAGE_PORTRAIT_MIN_WIDTH_DP
    }

    var pagedByTap by rememberSaveable(galleryID, settings.readerOrientation, settings.readerPagedOnTap) { mutableStateOf(false) }
    var rightToLeftByTap by rememberSaveable(galleryID, settings.readerDirectionFromFirstTap) { mutableStateOf<Boolean?>(null) }

    val pagingOnTap = settings.readerOrientation == ReaderOrientation.VERTICAL && settings.readerPagedOnTap
    val paged = pagingOnTap && pagedByTap
    val vertical = settings.readerOrientation == ReaderOrientation.VERTICAL && !paged
    val directionFromTap = !vertical && settings.readerDirectionFromFirstTap
    val reverse = if (directionFromTap) rightToLeftByTap == true else settings.readerReverse
    val snap = paged || settings.readerSnap
    val paperEnabled = !vertical && settings.readerPaperTurn
    val fitToScreen = paperEnabled || paged || settings.readerPadding
    val webtoonSession = settings.usesWebtoonPosition
    val spreads = remember(galleryInfo, multipage, settings.multipageCover) {
        galleryInfo?.files?.let { buildSpreads(it, multipage, settings.multipageCover) }.orEmpty()
    }
    val webtoon = remember(webtoonSession, paged, spreads) {
        canScrollWebtoon(webtoonSession, paged, spreads)
    }
    val scroll = remember(galleryID, webtoon) { if (webtoon) WebtoonScroll(galleryID = galleryID) else null }

    val spreadRtl = when (settings.multipageOrder) {
        MultipageOrder.LTR -> false
        MultipageOrder.RTL -> true
        MultipageOrder.AUTO -> reverse
    }

    val contentScale =
        if (multipage && !webtoon && settings.multipageFit == MultipageFit.FILL) ContentScale.Crop
        else ContentScale.Fit

    // ReaderActivity handles screen-size changes without recreation. Start with a
    // fresh measurement so a rotation never interprets old pixels at the new width.
    val listState = key(if (webtoon) LocalWindowInfo.current.containerSize.width else 0) {
        rememberLazyListState(prefetchStrategy = remember { NeighbourPrefetchStrategy() })
    }
    val paper = if (paperEnabled && spreads.isNotEmpty()) rememberPaperPager(spreads, model::onPagesShown) else null
    val reversed = !vertical && reverse

    val insetsController = remember(activity, view) {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    // Bars swiped in over a fullscreen window are never reported to it, so the
    // reader shows the system bars itself and the toolbar goes with them. The
    // gallery opens with both out, and a tap on a page puts them away.
    var chromeVisible by rememberSaveable { mutableStateOf(true) }

    // The bars the reader opened are only there to be seen, and go on their own.
    // Ones asked for, or used before they went, stay until they are dismissed.
    var chromeAwaitsUse by rememberSaveable { mutableStateOf(true) }

    fun keepChrome() {
        chromeAwaitsUse = false
    }

    // Only while the reader is being looked at: bars that went in the background
    // are gone when the gallery is come back to.
    LaunchedEffect(chromeVisible, chromeAwaitsUse) {
        if (!chromeVisible || !chromeAwaitsUse) return@LaunchedEffect

        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(CHROME_LINGER)
            chromeVisible = false
        }
    }

    LifecycleResumeEffect(insetsController, chromeVisible) {
        insetsController?.run {
            if (chromeVisible) show(WindowInsetsCompat.Type.systemBars())
            else hide(WindowInsetsCompat.Type.systemBars())
        }

        onPauseOrDispose { }
    }

    fun spreadOf(page: Int) = spreads.indexOfFirst { page - 1 in it }

    // Where a turn is headed, so a second turn before the list has moved goes on
    // from there rather than from the page the list has not left yet.
    var turnTarget by remember { mutableStateOf<Int?>(null) }

    fun showSpread(spread: Int) {
        turnTarget = spread

        scope.launch {
            try {
                listState.scrollToItem(spread)
            } finally {
                if (turnTarget == spread) turnTarget = null
            }
        }
    }

    fun turn(delta: Int) {
        if (spreads.isEmpty()) return
        if (paper != null) {
            paper.turn(delta)
            return
        }

        val from = turnTarget ?: listState.firstVisibleItemIndex
        val target = spreadAfterTurn(from, delta, spreads.size) ?: return
        showSpread(target)
    }

    // Straight there rather than animated: this is a page picked out by hand,
    // not a turn, and the spreads in between are not worth scrolling past.
    val jumpToPage: (Int) -> Unit = { page ->
        val spread = spreadOf(page)

        if (paper != null) paper.jump(spread)
        else if (spread >= 0 && spread != listState.firstVisibleItemIndex) {
            turnTarget = null
            scope.launch { listState.scrollToItem(spread) }
        }
    }

    fun startScrolling(playback: WebtoonScroll) {
        if (!listState.canScrollForward) return
        model.pageTurnInterval = null
        model.cameraEnabled = false
        playback.playing = true
        chromeVisible = false
    }

    val onTap: (Float) -> Unit = { x ->
        val onSide = x !in CHROME_TAP_REGION

        when {
            scroll?.playing == true -> {
                scroll.playing = false
                chromeVisible = true
                keepChrome()
            }
            pagingOnTap && !paged && onSide -> {
                pagedByTap = true
                chromeVisible = false
            }
            chromeVisible -> chromeVisible = false
            !onSide -> {
                chromeVisible = true
                keepChrome()
            }
            directionFromTap && rightToLeftByTap == null -> {
                rightToLeftByTap = x < 0.5f
                turn(1)
            }
            else -> turn(if (settings.tapSides && (x < 0.5f) != reversed) -1 else 1)
        }
    }

    BackHandler(enabled = paged) { pagedByTap = false }

    val currentOnTap by rememberUpdatedState(onTap)

    LaunchedEffect(spreads, vertical, paper, webtoonSession, webtoon, listState) {
        if (spreads.isEmpty()) return@LaunchedEffect

        val page = model.pageToShow(webtoonSession)
        val spread = spreadOf(page)
        if (paper != null) {
            paper.jump(spread.coerceAtLeast(0))
            return@LaunchedEffect
        }
        if (spread >= 0) {
            val offset = if (webtoon) model.verticalOffsetFor(page) else null
            listState.restoreReaderPosition(spread, offset)
        }

        snapshotFlow { listState.shownSpreads(webtoon) }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { (first, last, offset) ->
                if (last < spreads.size)
                    model.onPagesShown(spreads[first].first() + 1, spreads[last].last() + 1, offset)
            }
    }

    val forward = when {
        vertical -> if (reverse) ScreenDirection.UP else ScreenDirection.DOWN
        reverse != (LocalLayoutDirection.current == LayoutDirection.Rtl) -> ScreenDirection.LEFT
        else -> ScreenDirection.RIGHT
    }

    VolumePageTurnHandler(forward) { turn(it) }

    // A window in touch mode spends the first arrow, page or space key on giving
    // something focus and drops it, so the reader holds focus from the start.
    val keyFocus = remember { FocusRequester() }

    LaunchedEffect(keyFocus) { keyFocus.requestFocus() }

    val eyeBlink = remember { EyeBlinkState() }
    val readySpreads = remember(galleryID) { mutableStateMapOf<List<Int>, Boolean>() }

    var cameraStep by rememberSaveable { mutableStateOf(CameraStep.IDLE) }
    val permission = Manifest.permission.CAMERA
    fun advanceCamera(granted: Boolean) {
        val rationale = !granted && activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        cameraStep = cameraStep.next(granted, rationale)
        if (granted) model.cameraEnabled = true
    }

    fun cameraGranted() = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (cameraStep == CameraStep.REQUEST) advanceCamera(granted)
    }
    val cameraSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (cameraStep == CameraStep.SETTINGS) advanceCamera(cameraGranted())
    }

    fun requestCamera() {
        advanceCamera(cameraGranted())
        when (cameraStep) {
            CameraStep.REQUEST -> cameraPermissionLauncher.launch(permission)
            CameraStep.SETTINGS -> {
                try {
                    cameraSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + context.packageName)))
                } catch (error: RuntimeException) {
                    if (error !is ActivityNotFoundException && error !is SecurityException) throw error
                    cameraStep = CameraStep.IDLE
                    Toast.makeText(context, R.string.reader_camera_settings_hint, Toast.LENGTH_LONG).show()
                }
            }
            else -> Unit
        }
    }

    fun toggleCamera() {
        scroll?.playing = false
        if (model.cameraEnabled) model.cameraEnabled = false
        else if (cameraStep == CameraStep.IDLE) requestCamera()
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val downloadState = Downloads.state(galleryID)
    val notFound = downloadState is DownloadState.NotFound

    val resumed = lifecycleOwner.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)

    // Unsaving a finished download deletes the pages along with the folder, so a
    // gallery the downloader has forgotten is fetched again, not only on resume.
    LaunchedEffect(resumed, downloadState == null) {
        if (resumed && downloadState == null)
            DownloadService.download(context, galleryID, priority = true)
    }
    val failure = (downloadState as? DownloadState.Failed)?.reason
    LaunchedEffect(downloadState == DownloadState.Paused) {
        if (downloadState != DownloadState.Paused) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            context.getString(R.string.download_paused),
            actionLabel = context.getString(R.string.download_resume),
            duration = SnackbarDuration.Indefinite,
        )
        if (result == SnackbarResult.ActionPerformed) DownloadService.resume(context, galleryID)
    }

    LaunchedEffect(notFound) {
        if (notFound)
            snackbarHostState.showSnackbar(
                context.getString(R.string.reader_failed_to_find_gallery),
                duration = SnackbarDuration.Indefinite,
            )
    }

    // The pages that did land are still worth reading, so the gallery stays on
    // screen with the reason and a way to ask for the rest again.
    LaunchedEffect(failure) {
        if (failure == null) return@LaunchedEffect

        val result = snackbarHostState.showSnackbar(
            context.getString(failure.message()),
            actionLabel = if (failure == DownloadFailure.OTHER_DESTINATION) null
                else context.getString(R.string.reader_fab_retry),
            withDismissAction = failure == DownloadFailure.OTHER_DESTINATION,
            duration = SnackbarDuration.Indefinite,
        )

        if (result == SnackbarResult.ActionPerformed) {
            val manager = DownloadManager.getInstance(context)
            if (manager.isPending(galleryID)) DownloadService.resume(context, galleryID)
            else DownloadService.download(context, galleryID, priority = true, save = manager.isSaved(galleryID))
        }
    }

    var optionsOpen by remember { mutableStateOf(false) }
    var pageGridOpen by remember { mutableStateOf(false) }

    // Which page the sheet's buttons act on: the one long pressed, or the first
    // of the spread on screen when the sheet was opened from the bar.
    var targetPage by rememberSaveable { mutableIntStateOf(0) }
    val actedPage = targetPage.takeIf { it > 0 } ?: model.currentPage

    suspend fun pageImage(page: Int): PageImage? = withContext(Dispatchers.IO) {
        model.cache.getImage(page - 1)?.let { file ->
            PageImage(file.uri, "LumiPupil-$galleryID-$page.${file.name.substringAfterLast('.', "webp")}")
        }
    }

    // Which page the picker is being asked about, kept as the page itself: the
    // answer can outlive this process, and the page is looked up again for it.
    var pageToSave by rememberSaveable { mutableIntStateOf(0) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(SAVED_PAGE_MIME_TYPE)
    ) { target ->
        val page = pageToSave
        pageToSave = 0

        if (target == null || page <= 0) return@rememberLauncherForActivityResult

        scope.launch {
            val message = runCatching {
                val image = pageImage(page) ?: error("Page $page is not on the device")

                context.copyImage(image.source, target)
            }.fold(
                onSuccess = { R.string.reader_image_saved },
                onFailure = { R.string.reader_image_save_failed },
            )

            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    // A page still on its way has nothing to hand over, and saying so beats a
    // button that does nothing.
    fun savePage() = scope.launch {
        val image = pageImage(actedPage)

        if (image == null) {
            Toast.makeText(context, R.string.reader_image_save_failed, Toast.LENGTH_SHORT).show()
            return@launch
        }

        pageToSave = actedPage
        saveLauncher.launch(image.displayName)
    }

    fun sharePage() = scope.launch {
        val image = pageImage(actedPage)

        if (image == null) {
            Toast.makeText(context, R.string.reader_image_share_failed, Toast.LENGTH_SHORT).show()
            return@launch
        }

        runCatching { context.shareImage(image) }.onFailure {
            Toast.makeText(context, R.string.reader_image_share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // Saving or sharing a page is offered where a page was named: a long press
    // picks one out, while the bar is about the gallery as a whole.
    val quickActions = buildList {
        add(
            ReaderQuickAction(
                label = stringResource(R.string.reader_action_favorite),
                icon = {
                    painterResource(
                        if (favorites.contains(galleryID)) R.drawable.ic_star_filled
                        else R.drawable.ic_star_empty
                    )
                },
            ) {
                favorites.toggle(galleryID)
            }
        )

        if (targetPage > 0) {
            add(
                ReaderQuickAction(
                    label = stringResource(R.string.reader_save_page, actedPage),
                    icon = { painterResource(R.drawable.download) },
                ) {
                    optionsOpen = false
                    savePage()
                }
            )

            add(
                ReaderQuickAction(
                    label = stringResource(R.string.reader_share_page, actedPage),
                    icon = { rememberVectorPainter(Icons.Default.Share) },
                ) {
                    optionsOpen = false
                    sharePage()
                }
            )
        }

        add(
            ReaderQuickAction(
                label = stringResource(R.string.reader_action_share_gallery),
                icon = { rememberVectorPainter(Icons.Default.Link) },
            ) {
                optionsOpen = false
                context.shareGallery(galleryID, galleryInfo?.displayTitle.orEmpty())
            }
        )
    }

    var timerDialogShown by remember { mutableStateOf(false) }

    val download = rememberGalleryDownload(galleryID)
    val save = rememberSaveAction(galleryID, priority = true)
    val repairSaved = rememberDownloadPermission {
        val manager = DownloadManager.getInstance(context)
        when {
            manager.canVerify(galleryID) -> DownloadService.verify(context, galleryID)
            manager.isPending(galleryID) -> DownloadService.resume(context, galleryID)
            else -> Toast.makeText(context, R.string.download_verify_busy, Toast.LENGTH_SHORT).show()
        }
    }
    var confirmRemove by remember { mutableStateOf(false) }

    val actions = listOfNotNull(
        ReaderAction(
            label = stringResource(
                when (download) {
                    is GalleryDownload.Running -> if (download.paused) R.string.download_resume
                        else R.string.download_pause
                    GalleryDownload.Saved -> R.string.gallery_remove_download
                    else -> R.string.reader_fab_download
                }
            ),
            icon = {
                when (download) {
                    is GalleryDownload.Running -> if (download.paused) rememberVectorPainter(Icons.Default.PlayArrow)
                        else downloadingPainter()
                    GalleryDownload.Saved -> rememberVectorPainter(Icons.Default.Close)
                    else -> painterResource(R.drawable.ic_download)
                }
            },
            progress = when (download) {
                is GalleryDownload.Running -> if (download.total > 0) download.completed.toFloat() / download.total else 0f
                else -> null
            },
        ) {
            when (download) {
                is GalleryDownload.Running -> if (download.paused) save()
                    else DownloadService.pause(context, galleryID)
                GalleryDownload.Saved -> confirmRemove = true
                else -> save()
            }
        },
        ReaderAction(
            label = stringResource(if (model.cameraEnabled) R.string.reader_fab_auto_cancel else R.string.reader_fab_auto),
            icon = { painterResource(if (model.cameraEnabled) R.drawable.eye_off_white else R.drawable.eye_white) },
        ) {
            toggleCamera()
        },
        ReaderAction(
            label = stringResource(if (model.pageTurnInterval != null) R.string.reader_fab_timer_cancel else R.string.reader_fab_timer),
            icon = { painterResource(if (model.pageTurnInterval != null) R.drawable.timer_off_white else R.drawable.timer_white) },
        ) {
            if (model.pageTurnInterval != null) model.pageTurnInterval = null
            else timerDialogShown = true
        },
        if (scroll == null) null else ReaderAction(
            label = stringResource(R.string.webtoon_scroll),
            icon = { rememberVectorPainter(Icons.Default.Speed) },
        ) {
            scroll.editing = true
        },
    )

    val background = MaterialTheme.colorScheme.background
    val downloadedPages = rememberDownloadedPages(galleryID, model.pageCount)
    val pageSlider = remember(galleryID) { ReaderPageSlider() }

    val overlayOpen = optionsOpen || pageGridOpen || timerDialogShown || confirmRemove ||
        cameraStep != CameraStep.IDLE || pageToSave > 0 || !settings.readerPresetsIntroduced ||
        scroll?.editing == true
    val busy = if (paper != null) paper.target >= 0 else listState.isScrollInProgress || turnTarget != null
    val current = paper?.current ?: listState.firstVisibleItemIndex
    val interval = model.pageTurnInterval
    val autoReady = (interval != null || model.cameraEnabled) && resumed && !overlayOpen && !busy &&
        visibleSpreadsReady(spreads, current, model.visiblePages, readySpreads.keys)

    if (model.cameraEnabled) {
        val revision = pageSlider.revision
        EyeBlinkCamera(eyeBlink) { direction ->
            val delta = if (reversed) -direction else direction
            if (autoReady && pageSlider.allowsTurn(revision) &&
                spreadDownloaded(spreads.getOrNull(current + delta), downloadedPages))
                turn(delta)
        }
    }

    val scrollReady = if (scroll?.canRun(resumed, overlayOpen, turnTarget != null, pageSlider) == true) {
        val pageReady: (Int) -> Boolean = { index ->
            spreads.getOrNull(index)?.let { readySpreads[it] } == true
        }
        LaunchedEffect(listState, spreads, scroll, scroll.seconds, pageSlider.revision) {
            listState.scrollWebtoon(scroll.seconds, pageReady)
            scroll.playing = false
        }
        // Observe readiness changes, not the scroll offset on every frame.
        remember(listState, spreads, readySpreads) {
            derivedStateOf { listState.webtoonPagesReady(pageReady) }
        }.value
    } else false

    val atEnd = interval != null && (current == spreads.lastIndex || (paper == null && !listState.canScrollForward))
    val timerReady = interval != null && autoReady &&
        (atEnd || spreadDownloaded(spreads.getOrNull(current + 1), downloadedPages))
    if (interval != null || scroll?.playing == true) {
        ReaderPlaybackScreen(
            interrupted = !resumed || overlayOpen || pageSlider.active || scroll?.touching == true,
            ready = timerReady || scrollReady,
            download = downloadState,
        )
    }

    if (interval != null) {
        ReaderTurnTimer(
            seconds = interval,
            current = current,
            ready = timerReady,
            atEnd = atEnd,
            slider = pageSlider,
        ) {
            if (atEnd) model.pageTurnInterval = null else turn(1)
        }
    }

    Scaffold(
        bottomBar = {
            AnimatedVisibility(
                visible = chromeVisible,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                ReaderBottomBar(
                    currentPage = model.currentPage,
                    pageCount = model.pageCount,
                    reversed = reversed,
                    downloadedPages = downloadedPages,
                    slider = pageSlider,
                    onInteraction = ::keepChrome,
                    onPageGridClick = { pageGridOpen = true },
                    onOptionsClick = {
                        targetPage = 0
                        optionsOpen = true
                    },
                    onPageSelected = jumpToPage,
                )
            }
        },
        modifier = Modifier
            .focusRequester(keyFocus)
            .focusable(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = background,
        contentWindowInsets = WindowInsets.systemBars,
    ) { padding ->
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .pauseOnTouch(scroll)
                .pointerInput(Unit) { detectTapGestures { currentOnTap(it.x / size.width.coerceAtLeast(1)) } }
        ) {
            val viewport = IntSize(constraints.maxWidth, constraints.maxHeight)

            @Composable
            fun SpreadContent(spread: List<Int>, item: LazyItemScope? = null) {
                val files = galleryInfo!!.files
                val width = spread.sumOf { files[it].width }
                val height = spread.maxOf { files[it].height }
                val ratio = if (width > 0 && height > 0) width.toFloat() / height else 1f
                ReaderSpread(
                    galleryID = galleryID,
                    cache = model.cache,
                    pages = if (spreadRtl) spread.asReversed() else spread,
                    label = spread.joinToString("-") { (it + 1).toString() },
                    size = spreadSize(viewport, ratio, fitToScreen, vertical),
                    contentScale = contentScale,
                    onTap = onTap,
                    visiblePages = model.visiblePages,
                    onDisplayed = model::onSpreadDisplayed,
                    onRecover = {
                        if (DownloadManager.getInstance(context).isSaved(galleryID)) repairSaved()
                        else DownloadService.download(context, galleryID, priority = true)
                    },
                    onReadyChange = { ready ->
                        if (ready) readySpreads[spread] = true else readySpreads.remove(spread)
                    },
                    onLongPress = { page ->
                        keepChrome()
                        targetPage = page + 1
                        optionsOpen = true
                    },
                    modifier = when {
                        item == null -> Modifier.fillMaxSize()
                        fitToScreen -> with(item) { Modifier.fillParentMaxSize() }
                        vertical -> Modifier.fillMaxWidth().aspectRatio(ratio)
                        else -> with(item) {
                            Modifier
                                .widthIn(max = maxWidth)
                                .fillParentMaxHeight()
                                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                        }
                    },
                )
            }

            val content: LazyListScope.() -> Unit = {
                items(spreads, key = { it.first() }) { SpreadContent(it, this) }
            }

            val flingBehavior =
                if (snap) rememberPageFlingBehavior(listState)
                else ScrollableDefaults.flingBehavior()

            if (paper != null)
                PaperPager(paper, reversed = forward == ScreenDirection.LEFT) { SpreadContent(spreads[it]) }
            else if (vertical)
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize(),
                    reverseLayout = reverse,
                    verticalArrangement = Arrangement.spacedBy(SpreadSpacing),
                    flingBehavior = flingBehavior,
                    content = content,
                )
            else
                LazyRow(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize(),
                    reverseLayout = reverse,
                    horizontalArrangement = Arrangement.spacedBy(SpreadSpacing),
                    flingBehavior = flingBehavior,
                    content = content,
                )

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = padding.calculateBottomPadding())
            ) {
                AnimatedVisibility(
                    visible = chromeVisible,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                ) {
                    ReaderTopBar(
                        title = galleryInfo?.displayTitle ?: stringResource(R.string.reader_loading),
                        favorite = favorites.contains(galleryID),
                        onBack = { activity?.finish() },
                        onFavoriteToggle = {
                            keepChrome()
                            favorites.toggle(galleryID)
                        },
                        playback = {
                            if (scroll != null) {
                                ScrollPlaybackButton(scroll.playing, listState.canScrollForward) {
                                    keepChrome()
                                    if (scroll.playing) scroll.playing = false else startScrolling(scroll)
                                }
                            }
                        },
                    )
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    EyeBlinkCard(
                        state = eyeBlink,
                        visible = model.cameraEnabled,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp),
                    )

                    if (vertical)
                        FastScroller(
                            state = listState,
                            reverseLayout = reverse,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .fillMaxHeight()
                                .padding(end = padding.calculateEndPadding(LocalLayoutDirection.current)),
                        )
                }
            }
        }
    }

    if (scroll?.editing == true)
        WebtoonSpeedDialog(
            initial = scroll.seconds,
            canStart = listState.canScrollForward,
            onDismiss = { scroll.editing = false },
            onApply = { seconds ->
                scroll.editing = false
                scroll.setSpeed(seconds)
                startScrolling(scroll)
            },
        )

    if (timerDialogShown)
        NumberPickerDialog(
            title = stringResource(R.string.reader_timer_interval),
            range = 1..MAX_PAGE_TURN_INTERVAL,
            initial = Preferences[PAGE_TURN_INTERVAL_KEY, DEFAULT_PAGE_TURN_INTERVAL],
            onConfirm = { interval ->
                timerDialogShown = false
                Preferences[PAGE_TURN_INTERVAL_KEY] = interval
                scroll?.playing = false
                model.pageTurnInterval = interval
            },
            onDismiss = { timerDialogShown = false },
        )

    if (confirmRemove)
        RemoveDownloadDialog(
            galleryID = galleryID,
            title = galleryInfo?.displayTitle.orEmpty(),
            onDismiss = { confirmRemove = false },
        )

    if (pageGridOpen)
        ReaderPageGridSheet(
            cache = model.cache,
            pageCount = model.pageCount,
            currentPage = model.currentPage,
            downloadedPages = downloadedPages,
            onPageSelected = { page ->
                pageGridOpen = false
                jumpToPage(page)
            },
            onDismiss = { pageGridOpen = false },
        )

    if (optionsOpen)
        ReaderOptionsSheet(
            galleryID = galleryID,
            quickActions = quickActions,
            actions = actions,
            onDismiss = { optionsOpen = false },
        )

    if (!settings.readerPresetsIntroduced)
        ReaderPresetIntroDialog()

    if (cameraStep == CameraStep.EXPLAIN || cameraStep == CameraStep.OFFER_SETTINGS) {
        val blocked = cameraStep == CameraStep.OFFER_SETTINGS
        val cancel = { cameraStep = CameraStep.IDLE }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text(stringResource(R.string.reader_fab_auto)) },
            text = { Text(stringResource(if (blocked) R.string.reader_camera_settings_hint else R.string.camera_denied)) },
            confirmButton = {
                TextButton(onClick = ::requestCamera) {
                    Text(stringResource(if (blocked) R.string.reader_camera_settings else R.string.notification_request_again))
                }
            },
            dismissButton = {
                TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

// AUTO may still lay out every tall image on its own in landscape.
internal fun canScrollWebtoon(webtoonSession: Boolean, paged: Boolean, spreads: List<List<Int>>) =
    webtoonSession && !paged && spreads.isNotEmpty() && spreads.all { it.size == 1 }

internal enum class CameraStep {
    IDLE, REQUEST, EXPLAIN, OFFER_SETTINGS, SETTINGS;

    // No rationale can mean the first request or a permanent denial. Only
    // offer settings after the platform actually returned a denial.
    fun next(granted: Boolean, rationale: Boolean): CameraStep {
        if (granted) return IDLE
        return when (this) {
            IDLE -> if (rationale) EXPLAIN else REQUEST
            EXPLAIN -> REQUEST
            REQUEST -> if (rationale) EXPLAIN else OFFER_SETTINGS
            OFFER_SETTINGS -> SETTINGS
            SETTINGS -> IDLE
        }
    }
}

private const val DOWNLOADED_PAGES_POLL_INTERVAL = 1000L

/**
 * Which of the gallery's pages have downloaded. Image progress is not snapshot
 * state, so it is asked after while composed, until every page is in.
 */
@Composable
private fun rememberDownloadedPages(galleryID: Int, pageCount: Int): List<Boolean> {
    val pages by produceState(emptyList<Boolean>(), galleryID, pageCount) {
        while (true) {
            value = List(pageCount) { Downloads.imageProgress(galleryID, it) is ImageProgress.Complete }

            if (value.isNotEmpty() && value.all { it }) break

            delay(DOWNLOADED_PAGES_POLL_INTERVAL)
        }
    }

    return pages
}

/** Turns at most one page per fling, the way a pager does. */
@Composable
private fun rememberPageFlingBehavior(state: LazyListState) = rememberSnapFlingBehavior(
    remember(state) {
        val provider = SnapLayoutInfoProvider(state, SnapPosition.Start)

        object : SnapLayoutInfoProvider by provider {
            override fun calculateApproachOffset(velocity: Float, decayOffset: Float) = 0f
        }
    }
)

/**
 * Keeps the spread either side of the one on screen composed, so a turn onto it
 * is already drawn rather than put together on arrival.
 */
@OptIn(ExperimentalFoundationApi::class)
private class NeighbourPrefetchStrategy : LazyListPrefetchStrategy {
    private val handles = mutableMapOf<Int, LazyLayoutPrefetchState.PrefetchHandle>()

    override fun LazyListPrefetchScope.onScroll(delta: Float, layoutInfo: LazyListLayoutInfo) {
        keepNeighbours(layoutInfo)
    }

    override fun LazyListPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyListLayoutInfo) {
        keepNeighbours(layoutInfo)
    }

    override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) {}

    private fun LazyListPrefetchScope.keepNeighbours(layoutInfo: LazyListLayoutInfo) {
        val visible = layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return

        val wanted = (visible.first().index - 1)..(visible.last().index + 1)

        handles.keys.filter { it !in wanted }.forEach { handles.remove(it)?.cancel() }

        for (index in wanted) {
            if (index < 0 || index >= layoutInfo.totalItemsCount) continue
            if (visible.any { it.index == index } || index in handles) continue

            handles[index] = schedulePrefetch(index)
        }
    }
}

/**
 * The box a spread is laid out in, which is the size its image is asked for at.
 * It mirrors the modifier the spread is given: the whole viewport when pages are
 * fitted to the screen, and otherwise the aspect the spread is drawn at.
 */
private fun spreadSize(viewport: IntSize, ratio: Float, padding: Boolean, vertical: Boolean) = when {
    padding -> viewport
    vertical -> IntSize(viewport.width, (viewport.width / ratio).roundToInt())
    else -> IntSize(
        (viewport.height * ratio).roundToInt().coerceAtMost(viewport.width),
        viewport.height,
    )
}

// Scrolling to the same spread would reset the offset inside a tall webtoon page.
internal fun spreadAfterTurn(current: Int, delta: Int, count: Int): Int? =
    (current + delta).takeIf { it != current && it in 0 until count }

internal fun verticalFraction(offset: Int, height: Int): Double? =
    if (height > 0) (offset.toDouble() / height).coerceIn(0.0, 1.0) else null

internal fun verticalPixels(fraction: Double?, height: Int): Int =
    if (fraction != null && fraction in 0.0..1.0 && height > 0) (fraction * height).roundToInt()
    else 0

internal suspend fun LazyListState.restoreReaderPosition(index: Int, fraction: Double?) {
    // First measure this image at the new viewport width. The previous page can
    // have a completely different height, even for adjacent images in one work.
    scrollToItem(index)
    if (fraction == null || fraction <= 0.0) return
    val page = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val offset = verticalPixels(fraction, page.size)
    if (offset > 0) scrollToItem(index, offset)
}

internal data class ShownSpreads(val first: Int, val last: Int, val verticalOffset: Double?)

/** The first spread on screen and the last one fully shown. */
internal fun LazyListState.shownSpreads(webtoon: Boolean): ShownSpreads? {
    val info: LazyListLayoutInfo = layoutInfo
    if (info.visibleItemsInfo.isEmpty()) return null

    val first = firstVisibleItemIndex
    val lastFullyShown = info.visibleItemsInfo
        .lastOrNull { it.offset + it.size <= info.viewportEndOffset }
        ?.index ?: first

    val offset = if (webtoon) {
        val height = info.visibleItemsInfo.firstOrNull { it.index == first }?.size ?: return null
        verticalFraction(firstVisibleItemScrollOffset, height)
    } else null
    return ShownSpreads(first, maxOf(first, lastFullyShown), offset)
}
