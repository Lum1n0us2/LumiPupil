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
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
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
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.ui.compose.FastScroller
import xyz.quaver.pupil.ui.compose.VolumePageTurnHandler
import xyz.quaver.pupil.ui.compose.rememberSaveAction
import xyz.quaver.pupil.ui.viewmodel.ReaderViewModel
import xyz.quaver.pupil.util.MultipageFit
import xyz.quaver.pupil.util.MultipageOrder
import xyz.quaver.pupil.util.PageImage
import xyz.quaver.pupil.util.Preferences
import xyz.quaver.pupil.util.ReaderLayout
import xyz.quaver.pupil.util.ReaderOrientation
import xyz.quaver.pupil.util.buildSpreads
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.message
import xyz.quaver.pupil.util.saveToDownloadFolder
import xyz.quaver.pupil.util.shareImage

private const val PAGE_TURN_INTERVAL_KEY = "reader_timer_interval"
private const val MAX_PAGE_TURN_INTERVAL = 60
private const val DEFAULT_PAGE_TURN_INTERVAL = 5

private const val MULTIPAGE_PORTRAIT_MIN_WIDTH_DP = 600

private val CHROME_TAP_REGION = 1 / 3f..2 / 3f

private val SpreadSpacing = 8.dp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalAnimationGraphicsApi::class)
@Composable
fun ReaderScreen(model: ReaderViewModel) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()

    val settings = settings.value
    val galleryID = model.galleryID
    val galleryInfo = model.galleryInfo

    val multipage = when (settings.readerLayout) {
        ReaderLayout.SINGLE -> false
        ReaderLayout.DOUBLE -> true
        ReaderLayout.AUTO ->
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
                settings.multipagePortrait && configuration.screenWidthDp >= MULTIPAGE_PORTRAIT_MIN_WIDTH_DP
    }

    val vertical = settings.readerOrientation == ReaderOrientation.VERTICAL
    val reverse = settings.readerReverse

    val spreadRtl = when (settings.multipageOrder) {
        MultipageOrder.LTR -> false
        MultipageOrder.RTL -> true
        MultipageOrder.AUTO -> reverse
    }

    val contentScale =
        if (multipage && settings.multipageFit == MultipageFit.FILL) ContentScale.Crop
        else ContentScale.Fit

    val spreads = remember(galleryInfo, multipage, settings.multipageCover) {
        galleryInfo?.files?.let { buildSpreads(it, multipage, settings.multipageCover) }.orEmpty()
    }

    val listState = rememberLazyListState()
    val reversed = !vertical && reverse

    val insetsController = remember(activity, view) {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    // Bars swiped in over a fullscreen window are never reported to it, so the
    // reader shows the system bars itself and the toolbar goes with them.
    var chromeVisible by rememberSaveable { mutableStateOf(false) }

    LifecycleResumeEffect(insetsController, chromeVisible) {
        insetsController?.run {
            if (chromeVisible) show(WindowInsetsCompat.Type.systemBars())
            else hide(WindowInsetsCompat.Type.systemBars())
        }

        onPauseOrDispose { }
    }

    fun spreadOf(page: Int) = spreads.indexOfFirst { page - 1 in it }

    fun turn(delta: Int) {
        if (spreads.isEmpty()) return

        scope.launch {
            listState.scrollToItem((listState.firstVisibleItemIndex + delta).coerceIn(0, spreads.lastIndex))
        }
    }

    fun onTap(x: Float) {
        when {
            chromeVisible -> chromeVisible = false
            x in CHROME_TAP_REGION -> chromeVisible = true
            else -> turn(if (settings.tapSides && (x < 0.5f) != reversed) -1 else 1)
        }
    }

    LaunchedEffect(spreads, vertical) {
        if (spreads.isEmpty()) return@LaunchedEffect

        val spread = spreadOf(model.pageToShow())
        if (spread >= 0) listState.scrollToItem(spread)

        snapshotFlow { listState.shownSpreads() }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { (first, last) ->
                if (last < spreads.size)
                    model.onPagesShown(spreads[first].first() + 1, spreads[last].last() + 1)
            }
    }

    VolumePageTurnHandler { turn(it) }

    model.pageTurnInterval?.let { interval ->
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }

        LaunchedEffect(interval) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(interval * 1000L)

                    if (listState.layoutInfo.totalItemsCount == 0) continue

                    if (!listState.canScrollForward) {
                        model.pageTurnInterval = null
                        return@repeatOnLifecycle
                    }

                    listState.scrollToItem(listState.firstVisibleItemIndex + 1)
                }
            }
        }
    }

    val eyeBlink = remember { EyeBlinkState() }

    if (model.cameraEnabled)
        EyeBlinkCamera(eyeBlink) { turn(if (reversed) -it else it) }

    var cameraDialogTitle by remember { mutableStateOf<Int?>(null) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) model.cameraEnabled = true
        else cameraDialogTitle = R.string.error
    }

    fun toggleCamera() {
        when {
            model.cameraEnabled -> model.cameraEnabled = false
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ->
                model.cameraEnabled = true
            activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA) ->
                cameraDialogTitle = R.string.warning
            else -> cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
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
            actionLabel = context.getString(R.string.reader_fab_retry),
            duration = SnackbarDuration.Indefinite,
        )

        if (result == SnackbarResult.ActionPerformed)
            DownloadService.download(context, galleryID)
    }

    var pageActions by remember { mutableStateOf<List<PageAction>?>(null) }

    fun showPageActions(pages: List<Int>) = scope.launch {
        val images = withContext(Dispatchers.IO) {
            pages.mapNotNull { page ->
                model.cache.getImage(page)?.let { file ->
                    page to PageImage(file.uri, "Pupil-$galleryID-${page + 1}.${file.name.substringAfterLast('.', "webp")}")
                }
            }
        }

        if (images.isEmpty()) return@launch

        pageActions = images.flatMap { (page, image) ->
            listOf(
                PageAction(context.getString(R.string.reader_save_page, page + 1)) {
                    scope.launch {
                        val message = runCatching { context.saveToDownloadFolder(image) }.fold(
                            onSuccess = { R.string.reader_image_saved },
                            onFailure = { R.string.reader_image_save_failed },
                        )

                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                },
                PageAction(context.getString(R.string.reader_share_page, page + 1)) {
                    scope.launch {
                        runCatching { context.shareImage(image) }.onFailure {
                            Toast.makeText(context, R.string.reader_image_share_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
        }
    }

    var goToPageShown by remember { mutableStateOf(false) }
    var timerDialogShown by remember { mutableStateOf(false) }

    var fabExpanded by remember { mutableStateOf(false) }
    var scrolledForward by remember { mutableStateOf(false) }

    val scrollDirectionConnection = remember(vertical, reverse) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val delta = if (vertical) available.y else available.x
                val forward = if (reverse) delta else -delta

                if (forward > 0f) scrolledForward = true
                else if (forward < 0f) scrolledForward = false

                return Offset.Zero
            }
        }
    }

    val saved = DownloadManager.getInstance(context).isSaved(galleryID)
    val save = rememberSaveAction(galleryID, priority = true)

    val fabActions = listOf(
        ReaderFabAction(
            label = stringResource(if (saved) R.string.reader_fab_download_cancel else R.string.reader_fab_download),
            icon = {
                if (saved && downloadState !is DownloadState.Complete) downloadingPainter()
                else painterResource(R.drawable.ic_download)
            },
        ) {
            if (saved) DownloadService.unsave(context, galleryID)
            else save()
        },
        ReaderFabAction(
            label = stringResource(R.string.reader_fab_retry),
            icon = { painterResource(R.drawable.refresh) },
        ) {
            DownloadService.download(context, galleryID)
        },
        ReaderFabAction(
            label = stringResource(if (model.cameraEnabled) R.string.reader_fab_auto_cancel else R.string.reader_fab_auto),
            icon = { painterResource(if (model.cameraEnabled) R.drawable.eye_off_white else R.drawable.eye_white) },
        ) {
            toggleCamera()
        },
        ReaderFabAction(
            label = stringResource(if (model.pageTurnInterval != null) R.string.reader_fab_timer_cancel else R.string.reader_fab_timer),
            icon = { painterResource(if (model.pageTurnInterval != null) R.drawable.timer_off_white else R.drawable.timer_white) },
            closesMenu = true,
        ) {
            if (model.pageTurnInterval != null) model.pageTurnInterval = null
            else timerDialogShown = true
        },
        ReaderFabAction(
            label = stringResource(R.string.reader_fab_fullscreen),
            icon = { painterResource(R.drawable.ic_fullscreen) },
            closesMenu = true,
        ) {
            chromeVisible = false
        },
    )

    val background = MaterialTheme.colorScheme.background

    Scaffold(
        floatingActionButton = {
            AnimatedVisibility(
                visible = chromeVisible && !scrolledForward,
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut(),
            ) {
                ReaderFabMenu(
                    expanded = fabExpanded,
                    onExpandedChange = { fabExpanded = it },
                    actions = fabActions,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = background,
        contentWindowInsets = WindowInsets.systemBars,
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val content: LazyListScope.() -> Unit = {
                items(spreads, key = { it.first() }) { spread ->
                    val files = galleryInfo!!.files
                    val width = spread.sumOf { files[it].width }
                    val height = spread.maxOf { files[it].height }
                    val ratio = if (width > 0 && height > 0) width.toFloat() / height else 1f

                    ReaderSpread(
                        galleryID = galleryID,
                        cache = model.cache,
                        pages = if (spreadRtl) spread.asReversed() else spread,
                        label = spread.joinToString("-") { (it + 1).toString() },
                        contentScale = contentScale,
                        onTap = ::onTap,
                        onLongPress = { showPageActions(spread) },
                        modifier = when {
                            settings.readerPadding -> Modifier.fillParentMaxSize()
                            vertical -> Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio)
                            else -> Modifier
                                .widthIn(max = maxWidth)
                                .fillParentMaxHeight()
                                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                        },
                    )
                }
            }

            val flingBehavior =
                if (settings.readerSnap) rememberPageFlingBehavior(listState)
                else ScrollableDefaults.flingBehavior()

            if (vertical)
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollDirectionConnection),
                    reverseLayout = reverse,
                    verticalArrangement = Arrangement.spacedBy(SpreadSpacing),
                    flingBehavior = flingBehavior,
                    content = content,
                )
            else
                LazyRow(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollDirectionConnection),
                    reverseLayout = reverse,
                    horizontalArrangement = Arrangement.spacedBy(SpreadSpacing),
                    flingBehavior = flingBehavior,
                    content = content,
                )

            Column(Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = chromeVisible,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                ) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = background,
                            scrolledContainerColor = background,
                        ),
                        title = {
                            Text(
                                galleryInfo?.title ?: stringResource(R.string.reader_loading),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        actions = {
                            IconButton(onClick = { favorites.toggle(galleryID) }) {
                                Image(
                                    rememberAnimatedVectorPainter(
                                        AnimatedImageVector.animatedVectorResource(R.drawable.avd_star),
                                        atEnd = favorites.contains(galleryID),
                                    ),
                                    contentDescription = null,
                                )
                            }

                            TextButton(onClick = { goToPageShown = true }, enabled = galleryInfo != null) {
                                Text(
                                    if (galleryInfo == null) stringResource(R.string.page_indicator_placeholder)
                                    else "${model.currentPage}/${model.pageCount}"
                                )
                            }
                        },
                    )
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                ) {
                    if (vertical)
                        FastScroller(
                            listState,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .fillMaxHeight()
                                .padding(
                                    bottom = padding.calculateBottomPadding(),
                                    end = padding.calculateEndPadding(LocalLayoutDirection.current),
                                ),
                            reversed = reverse,
                            snapToItems = settings.readerSnap,
                        )
                    else
                        FastScroller(
                            listState,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(bottom = padding.calculateBottomPadding()),
                            orientation = Orientation.Horizontal,
                            reversed = reverse,
                            snapToItems = settings.readerSnap,
                        )

                    downloadProgress(downloadState, model.pageCount)?.let { progress ->
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    EyeBlinkCard(
                        state = eyeBlink,
                        visible = model.cameraEnabled,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp),
                    )

                    ReaderOptionsSheet(handleVisible = chromeVisible && !scrolledForward)
                }
            }
        }
    }

    if (goToPageShown)
        NumberPickerDialog(
            title = stringResource(R.string.reader_go_to_page),
            range = 1..model.pageCount,
            initial = model.currentPage,
            onConfirm = { page ->
                goToPageShown = false
                spreadOf(page).takeIf { it >= 0 }?.let { scope.launch { listState.scrollToItem(it) } }
            },
            onDismiss = { goToPageShown = false },
        )

    if (timerDialogShown)
        NumberPickerDialog(
            title = stringResource(R.string.reader_timer_interval),
            range = 1..MAX_PAGE_TURN_INTERVAL,
            initial = Preferences[PAGE_TURN_INTERVAL_KEY, DEFAULT_PAGE_TURN_INTERVAL],
            onConfirm = { interval ->
                timerDialogShown = false
                Preferences[PAGE_TURN_INTERVAL_KEY] = interval
                model.pageTurnInterval = interval
            },
            onDismiss = { timerDialogShown = false },
        )

    pageActions?.let { actions ->
        PageActionsDialog(actions, onDismiss = { pageActions = null })
    }

    cameraDialogTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { cameraDialogTitle = null },
            title = { Text(stringResource(title)) },
            text = { Text(stringResource(R.string.camera_denied)) },
            confirmButton = {
                TextButton(onClick = { cameraDialogTitle = null }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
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

/** The first spread on screen and the last one fully shown. */
private fun LazyListState.shownSpreads(): Pair<Int, Int>? {
    val info: LazyListLayoutInfo = layoutInfo
    if (info.visibleItemsInfo.isEmpty()) return null

    val first = firstVisibleItemIndex
    val lastFullyShown = info.visibleItemsInfo
        .lastOrNull { it.offset + it.size <= info.viewportEndOffset }
        ?.index ?: first

    return first to maxOf(first, lastFullyShown)
}

private fun downloadProgress(state: DownloadState?, pageCount: Int): Float? = when (state) {
    is DownloadState.Complete, is DownloadState.Failed, DownloadState.NotFound -> null
    is DownloadState.Downloading -> if (pageCount > 0) state.completed.toFloat() / pageCount else 0f
    else -> 0f
}
