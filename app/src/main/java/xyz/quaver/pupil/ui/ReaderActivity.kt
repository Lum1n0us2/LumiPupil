/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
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

package xyz.quaver.pupil.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.view.*
import android.view.animation.Animation
import android.view.animation.AnticipateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.TranslateAnimation
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.vectordrawable.graphics.drawable.Animatable2Compat
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.vision.face.Face
import com.qtalk.recyclerviewfastscroller.RecyclerViewFastScroller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import xyz.quaver.pupil.R
import xyz.quaver.pupil.adapters.ReaderAdapter
import xyz.quaver.pupil.databinding.NumberpickerDialogBinding
import xyz.quaver.pupil.databinding.ReaderActivityBinding
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.readProgress
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.util.Crashlytics
import xyz.quaver.pupil.util.PageImage
import xyz.quaver.pupil.util.Preferences
import xyz.quaver.pupil.util.camera
import xyz.quaver.pupil.util.checkNotificationEnabled
import xyz.quaver.pupil.util.closeCamera
import xyz.quaver.pupil.util.copyImage
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.message
import xyz.quaver.pupil.util.requestNotificationPermission
import xyz.quaver.pupil.util.resumePage
import xyz.quaver.pupil.util.saveToPictures
import xyz.quaver.pupil.util.shareImage
import xyz.quaver.pupil.util.showNotificationPermissionExplanationDialog
import xyz.quaver.pupil.util.startCamera

private const val MAX_PAGE_TURN_INTERVAL = 60
private const val DEFAULT_PAGE_TURN_INTERVAL = 5

class ReaderActivity : BaseActivity() {

    private var galleryID = 0

    // The downloader fetches the images nearest this one first, so every assignment
    // reports it: the page indicator and the fetch order read the same number, and
    // a reader resuming mid-gallery does not wait on its first pages.
    private var currentPage = 0
        set(value) {
            field = value
            Downloads.focus(galleryID, value - 1)
        }
    private var furthestPage = 0

    //Index of the spread currentPage sits in
    private val currentSpread: Int
        get() = (binding.recyclerview.adapter as? ReaderAdapter)?.spreadOf(currentPage-1) ?: -1

    //Needs the width for two pages
    private val isMultipage: Boolean
        get() = Preferences["multipage", false] && when {
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE -> true
            Preferences["multipage_portrait", false] -> resources.configuration.screenWidthDp >= 600
            else -> false
        }

    //Page order decides which way the pages slide
    private val isRtl: Boolean
        get() = (binding.recyclerview.adapter as? ReaderAdapter)
            ?.let { if (it.isMultipage) it.isRtl else null } ?: Preferences["rtl", false]

    private var touchX = 0F

    //-1 when the tap lands on the side the reading starts from
    private val turn: Int
        get() {
            if (!Preferences["tap_sides", true])
                return 1

            val layoutManager = binding.recyclerview.layoutManager as? LinearLayoutManager ?: return 1

            return if (touchX < binding.recyclerview.width/2 != layoutManager.reverseLayout) -1 else 1
        }

    private var isScroll = true
    private var isFullscreen = false
    set(value) {
        field = value

        (binding.recyclerview.adapter as ReaderAdapter).isFullScreen = value
    }

    private lateinit var cache: Cache
    private val snapHelper = PagerSnapHelper()
    private var menu: Menu? = null

    private val requestPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted)
            toggleCamera()
        else
            AlertDialog.Builder(this)
                .setTitle(R.string.error)
                .setMessage(R.string.camera_denied)
                .setPositiveButton(android.R.string.ok) { _, _ ->}
                .show()
    }

    enum class Eye {
        LEFT,
        RIGHT
    }

    private var pageTurnTimer: Job? = null

    private var cameraEnabled = false
    private var eyeType: Eye? = null
    private var eyeTime: Long = 0L

    private lateinit var binding: ReaderActivityBinding

    private var systemBars = Insets.NONE

    private var pendingSave: PageImage? = null

    private val createDocumentLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("image/*")) { uri ->
        val image = pendingSave ?: return@registerForActivityResult
        pendingSave = null

        if (uri != null)
            savePage { copyImage(image.source, uri) }
    }

    private val requestNotificationPermssionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (!isGranted) {
            showNotificationPermissionExplanationDialog(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ReaderActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Before initView, matching the point onFinishInflate would have
        // attached a RecyclerView child: the scroller reads the adapter here
        // and copes with it not being set yet.
        binding.scroller.attachFastScrollerToRecyclerView(binding.recyclerview)

        title = getString(R.string.reader_loading)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)

        handleIntent(intent)
        cache = Cache.getInstance(this, galleryID)
        Downloads.reading = galleryID
        Crashlytics.setCustomKey("GalleryID", galleryID)

        if (galleryID == 0) {
            finish()
            return
        }

        initDownloadListener()
        initView()
        applyWindowInsets()

        onBackPressedDispatcher.addCallback(this) {
            if (isScroll && !isFullscreen) {
                if (!DownloadManager.getInstance(this@ReaderActivity).isDownloading(galleryID))
                    DownloadService.cancel(this@ReaderActivity, galleryID)

                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                return@addCallback
            }

            if (isFullscreen) {
                isFullscreen = false
                fullscreen(false)
            }

            if (!isScroll) {
                isScroll = true
                scrollMode(true)
            }
        }
    }

    // The pages stay edge to edge; only the chrome drawn over them is inset.
    // AppCompat already offsets the action bar itself, but leaves the status
    // bar strip above it transparent, so the clock would sit on the artwork.
    private fun applyWindowInsets() {
        val fabMargin = resources.getDimensionPixelSize(R.dimen.reader_fab_margin)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // ActionBarOverlayLayout folds the action bar's own height into the
            // top inset it hands down, so the status bar has to be read off the
            // window or the scrim comes out an action bar too tall.
            val statusBar = ViewCompat.getRootWindowInsets(view)
                ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: bars.top

            binding.statusBarScrim.updateLayoutParams { height = statusBar }

            // clipToPadding is off, so pages still travel under the bars while
            // scrolling; the padding is what lets the first and last one come
            // out from behind them at rest. bars.top already includes the
            // action bar, which is what the pages have to clear.
            binding.recyclerview.updatePadding(top = bars.top, bottom = bars.bottom)

            systemBars = bars
            applyFastScrollerTrackInsets()

            // The scroller only holds the track and the popup now, so insetting
            // it moves the handle off the navigation bar without narrowing the
            // pages. Both sides, because the track sits at the layout's end,
            // which is the left one when the reader is right to left.
            binding.scroller.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = bars.left
                rightMargin = bars.right
            }

            binding.fab.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = fabMargin + bars.bottom
                leftMargin = fabMargin + bars.left
                rightMargin = fabMargin + bars.right
            }

            insets
        }
    }

    // The track runs the height of the scroller, so its handle would ride
    // under the action bar and the gesture bar. The track is shortened instead
    // — but the margins are named for the ends of the track, not the edges of
    // the screen, so they only mean top and bottom while the scroller is
    // vertical. Fullscreen turns it horizontal, where the same values would
    // push the track in from the left and right, and there is nothing to avoid
    // there anyway.
    private fun applyFastScrollerTrackInsets() {
        val vertical = !isFullscreen

        binding.scroller.trackMarginStart = if (vertical) systemBars.top else 0
        binding.scroller.trackMarginEnd = if (vertical) systemBars.bottom else 0
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        galleryID = if (intent.action == Intent.ACTION_VIEW)
            intent.data?.lastPathSegment?.toIntOrNull() ?: 0
        else
            intent.getIntExtra("galleryID", 0)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.reader, menu)

        with(menu.findItem(R.id.reader_menu_favorite)) {
            if (favorites.contains(galleryID))
                (icon as Animatable).start()
        }

        this.menu = menu
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when(item.itemId) {
            R.id.reader_menu_page_indicator -> {
                // TODO: Switch to DialogFragment
                val binding = NumberpickerDialogBinding.inflate(layoutInflater, binding.root, false)

                with(binding.numberPicker) {
                    minValue = 1
                    maxValue = cache.metadata.galleryInfo?.files?.size ?: 0
                    value = currentPage
                }
                val dialog = AlertDialog.Builder(this).apply {
                    setView(binding.root)
                }.create()
                binding.okButton.setOnClickListener {
                    val recyclerView = this@ReaderActivity.binding.recyclerview
                    (recyclerView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset((recyclerView.adapter as ReaderAdapter).spreadOf(binding.numberPicker.value-1), 0)
                    dialog.dismiss()
                }

                dialog.show()
            }
            R.id.reader_menu_favorite -> {
                val id = galleryID
                val favorite = menu?.findItem(R.id.reader_menu_favorite) ?: return true

                if (favorites.contains(id)) {
                    favorites.remove(id)
                    favorite.icon = AnimatedVectorDrawableCompat.create(this, R.drawable.avd_star)
                } else {
                    favorites.add(id)
                    (favorite.icon as Animatable).start()
                }
            }
        }

        return true
    }

    override fun onResume() {
        super.onResume()

        Downloads.priority = 0

        // Every resume, not just the first: coming back to this gallery from
        // another one is the read that history is meant to be ordered by. The
        // guard below is about not re-commanding a fetch, which is a different
        // question.
        histories.add(galleryID)

        // Ahead of the fetch: resumeReading cannot say where this opens until the
        // gallery info lands a second later, and the fetch does not wait for it.
        // The page count recorded with the progress stands in for the one the
        // gallery info will give.
        readProgress[galleryID]?.let {
            Downloads.focus(galleryID, it.resumePage(it.pageCount) - 1)
        }

        // A gallery saved as an archive is commanded again even when this process
        // already counted it complete: its images live in the zip, and the service
        // is what unpacks them back into the cache this reads from.
        if (Downloads.state(galleryID) == null || cache.downloadArchive != null)
            DownloadService.download(this, galleryID, true)

        if (cameraEnabled)
            startCamera(this, cameraCallback)
    }

    override fun onPause() {
        super.onPause()
        closeCamera()

        val pageCount = (binding.recyclerview.adapter as? ReaderAdapter)?.pageCount ?: 0

        if (furthestPage > 0 && pageCount > 0)
            readProgress.record(galleryID, furthestPage, pageCount)

        Downloads.priority = galleryID
    }

    override fun onDestroy() {
        super.onDestroy()

        update = false

        if (Downloads.reading == galleryID) Downloads.reading = 0

        Downloads.unfocus(galleryID)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!volumePageTurnEnabled)
            return super.onKeyDown(keyCode, event)

        //currentPage is 1-based
        return when(keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                (binding.recyclerview.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(currentSpread-1, 0)
                showVolumePageTurnNotice(binding.root)

                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                (binding.recyclerview.layoutManager as LinearLayoutManager?)?.scrollToPositionWithOffset(currentSpread+1, 0)
                showVolumePageTurnNotice(binding.root)

                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        val adapter = binding.recyclerview.adapter as? ReaderAdapter ?: return

        if (adapter.isMultipage == isMultipage)
            return

        adapter.isMultipage = isMultipage
        adapter.notifyDataSetChanged()

        if (!isScroll)
            scrollMode(false)
        else
            (binding.recyclerview.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(currentSpread, 0)
    }

    private var update = true
    private fun initDownloadListener() {
        CoroutineScope(Dispatchers.Main).launch {
            while (update) {
                delay(1000)

                val state = Downloads.state(galleryID)

                if (state == null || state is DownloadState.Preparing)  //loading
                    continue

                if (state is DownloadState.NotFound) {
                    update = false
                    Snackbar
                        .make(binding.root, R.string.reader_failed_to_find_gallery, Snackbar.LENGTH_INDEFINITE)
                        .show()

                    return@launch
                }

                // The pages that did land are still worth reading, so the gallery is
                // left on screen with the reason and a way to ask for the rest again.
                if (state is DownloadState.Failed) {
                    update = false
                    Snackbar
                        .make(binding.root, state.reason.message(), Snackbar.LENGTH_INDEFINITE)
                        .setAction(R.string.reader_fab_retry) {
                            update = true
                            initDownloadListener()
                            DownloadService.download(this@ReaderActivity, galleryID)
                        }
                        .show()

                    binding.downloadProgressbar.visibility = View.GONE

                    return@launch
                }

                binding.downloadProgressbar.max = (binding.recyclerview.adapter as? ReaderAdapter)?.pageCount ?: 0
                binding.downloadProgressbar.progress = when (state) {
                    is DownloadState.Downloading -> state.completed
                    is DownloadState.Complete -> state.total
                }

                if (title == getString(R.string.reader_loading)) {
                    val galleryInfo = cache.metadata.galleryInfo

                    if (galleryInfo != null) {
                        with(binding.recyclerview.adapter as ReaderAdapter) {
                            this.galleryInfo = galleryInfo
                            notifyDataSetChanged()
                        }

                        resumeReading(galleryInfo.files.size)

                        title = galleryInfo.title
                        menu?.findItem(R.id.reader_menu_page_indicator)?.title =
                            "$currentPage/${galleryInfo.files.size}"

                        menu?.findItem(R.id.reader_type)?.icon = ContextCompat.getDrawable(this@ReaderActivity, R.drawable.hitomi)
                    }
                }

                if (state is DownloadState.Complete) {   //Download finished
                    binding.downloadProgressbar.visibility = View.GONE

                    animateDownloadFAB(false)
                }
            }
        }
    }

    // currentPage is set here rather than left to the scroll listener: the page
    // indicator is written from it as soon as this returns.
    private fun resumeReading(pageCount: Int) {
        val adapter = binding.recyclerview.adapter as ReaderAdapter
        val spread = adapter.spreadOf(readProgress[galleryID].resumePage(pageCount) - 1)

        if (spread <= 0)
            return

        currentPage = adapter.pageOf(spread) + 1
        (binding.recyclerview.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(spread, 0)
    }

    private fun initView() {
        with(binding.recyclerview) {
            adapter = ReaderAdapter(this@ReaderActivity, galleryID).apply {
                isMultipage = this@ReaderActivity.isMultipage

                onItemClickListener = {
                    if (isScroll) {
                        isScroll = false
                        isFullscreen = true

                        scrollMode(false)
                        fullscreen(true)
                    } else {
                        (binding.recyclerview.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(currentSpread+turn, 0)
                    }
                }

                onItemLongClickListener = { pages -> showPageImageMenu(pages) }
            }

            addOnItemTouchListener(object: RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(recyclerView: RecyclerView, event: MotionEvent): Boolean {
                    if (event.action == MotionEvent.ACTION_DOWN)
                        touchX = event.x

                    return false
                }
            })

            addOnScrollListener(object: RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    super.onScrolled(recyclerView, dx, dy)

                    if (dy < 0)
                        binding.fab.showMenuButton(true)
                    else if (dy > 0)
                        binding.fab.hideMenuButton(true)

                    val layoutManager = recyclerView.layoutManager as LinearLayoutManager
                    val adapter = recyclerView.adapter as ReaderAdapter

                    if (layoutManager.findFirstVisibleItemPosition() == -1)
                        return
                    currentPage = adapter.pageOf(layoutManager.findFirstVisibleItemPosition())+1

                    val lastShownSpread = maxOf(
                        layoutManager.findFirstVisibleItemPosition(),
                        layoutManager.findLastCompletelyVisibleItemPosition(),
                    )
                    furthestPage = maxOf(furthestPage, adapter.lastPageOf(lastShownSpread)+1)

                    menu?.findItem(R.id.reader_menu_page_indicator)?.title = "$currentPage/${adapter.pageCount}"
                }
            })
        }

        with(binding.downloadFab) {
            animateDownloadFAB(DownloadManager.getInstance(this@ReaderActivity).isSaved(galleryID)) //If download in progress, animate button

            setOnClickListener {
                requestNotificationPermission(
                    this@ReaderActivity,
                    requestNotificationPermssionLauncher
                ) {
                    // Saved or not, rather than downloading or not: a finished
                    // download is still saved, and the button still unsaves it.
                    if (DownloadManager.getInstance(this@ReaderActivity).isSaved(galleryID)) {
                        DownloadService.unsave(context, galleryID)
                        animateDownloadFAB(false)
                    } else {
                        DownloadService.download(context, galleryID, priority = true, save = true)
                        animateDownloadFAB(true)
                    }
                }
            }
        }

        with(binding.retryFab) {
            setImageResource(R.drawable.refresh)
            setOnClickListener {
                DownloadService.download(context, galleryID)
            }
        }

        with(binding.autoFab) {
            setImageResource(R.drawable.eye_white)
            setOnClickListener {
                when {
                    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> {
                        toggleCamera()
                    }
                    Build.VERSION.SDK_INT >= 23 && shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) -> {
                        AlertDialog.Builder(this@ReaderActivity)
                            .setTitle(R.string.warning)
                            .setMessage(R.string.camera_denied)
                            .setPositiveButton(android.R.string.ok) { _, _ ->}
                            .show()
                    }
                    else ->
                        requestPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }
        }

        with(binding.timerFab) {
            setImageResource(R.drawable.timer_white)
            setOnClickListener {
                binding.fab.close(true)
                togglePageTurnTimer()
            }
        }

        with(binding.fullscreenFab) {
            setImageResource(R.drawable.ic_fullscreen)
            setOnClickListener {
                isFullscreen = true
                fullscreen(isFullscreen)

                binding.fab.close(true)
            }
        }
    }

    private fun showPageImageMenu(pages: List<Int>) {
        val images = pages.mapNotNull { page ->
            cache.getImage(page)?.let { file ->
                page to PageImage(file.uri, "Pupil-$galleryID-${page+1}.${file.name.substringAfterLast('.', "webp")}")
            }
        }

        if (images.isEmpty())
            return

        val actions = images.flatMap { (page, image) ->
            listOf(
                getString(R.string.reader_save_page, page+1) to { savePage(image) },
                getString(R.string.reader_share_page, page+1) to {
                    lifecycleScope.launch {
                        runCatching { shareImage(image) }.onFailure {
                            Toast.makeText(this@ReaderActivity, R.string.reader_image_share_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    Unit
                }
            )
        }

        AlertDialog.Builder(this)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun savePage(image: PageImage) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            savePage { saveToPictures(image) }
        else {
            pendingSave = image
            createDocumentLauncher.launch(image.displayName)
        }
    }

    private fun savePage(save: suspend () -> Unit) {
        lifecycleScope.launch {
            val message = runCatching { save() }.fold(
                onSuccess = { R.string.reader_image_saved },
                onFailure = { R.string.reader_image_save_failed }
            )

            Toast.makeText(this@ReaderActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePageTurnTimer() {
        if (pageTurnTimer != null) {
            stopPageTurnTimer()
            return
        }

        val dialogBinding = NumberpickerDialogBinding.inflate(layoutInflater, binding.root, false)

        dialogBinding.title.setText(R.string.reader_timer_interval)

        with(dialogBinding.numberPicker) {
            minValue = 1
            maxValue = MAX_PAGE_TURN_INTERVAL
            value = Preferences["reader_timer_interval", DEFAULT_PAGE_TURN_INTERVAL]
        }

        val dialog = AlertDialog.Builder(this).setView(dialogBinding.root).create()

        dialogBinding.okButton.setOnClickListener {
            val interval = dialogBinding.numberPicker.value
            Preferences["reader_timer_interval"] = interval

            startPageTurnTimer(interval)
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun startPageTurnTimer(interval: Int) {
        with(binding.timerFab) {
            setImageResource(R.drawable.timer_off_white)
            labelText = getString(R.string.reader_fab_timer_cancel)
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        pageTurnTimer = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(interval * 1000L)

                    val layoutManager =
                        binding.recyclerview.layoutManager as? LinearLayoutManager ?: continue

                    if (binding.recyclerview.adapter?.itemCount == 0) continue

                    if (!binding.recyclerview.canTurnFurther(layoutManager)) {
                        stopPageTurnTimer()
                        return@repeatOnLifecycle
                    }

                    layoutManager.scrollToPositionWithOffset(currentSpread + 1, 0)
                }
            }
        }
    }

    // The last spread never becomes the first visible one while scrolling
    // vertically, so how far the list can still travel is what says the gallery
    // is over.
    private fun RecyclerView.canTurnFurther(layoutManager: LinearLayoutManager) =
        if (layoutManager.orientation == LinearLayoutManager.VERTICAL)
            canScrollVertically(1)
        else
            canScrollHorizontally(if (layoutManager.reverseLayout) -1 else 1)

    private fun stopPageTurnTimer() {
        pageTurnTimer?.cancel()
        pageTurnTimer = null

        with(binding.timerFab) {
            setImageResource(R.drawable.timer_white)
            labelText = getString(R.string.reader_fab_timer)
        }

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun fullscreen(isFullscreen: Boolean) {
        // FLAG_FULLSCREEN is a no-op once the app is edge to edge; the bars are
        // the inset controller's to hide, and swiping brings them back.
        with(WindowInsetsControllerCompat(window, binding.root)) {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

            if (isFullscreen) hide(WindowInsetsCompat.Type.systemBars())
            else show(WindowInsetsCompat.Type.systemBars())
        }

        if (isFullscreen) {
            supportActionBar?.hide()
            binding.statusBarScrim.visibility = View.GONE
            binding.fab.visibility = View.INVISIBLE
            binding.scroller.let {
                it.handleWidth = resources.getDimensionPixelSize(R.dimen.thumb_height)
                it.handleHeight = resources.getDimensionPixelSize(R.dimen.thumb_width)
                it.handleDrawable = ContextCompat.getDrawable(this, R.drawable.thumb_horizontal)
                it.fastScrollDirection = RecyclerViewFastScroller.FastScrollDirection.HORIZONTAL
            }
        } else {
            supportActionBar?.show()
            binding.statusBarScrim.visibility = View.VISIBLE
            binding.fab.visibility = View.VISIBLE
            binding.scroller.let {
                it.handleWidth = resources.getDimensionPixelSize(R.dimen.thumb_width)
                it.handleHeight = resources.getDimensionPixelSize(R.dimen.thumb_height)
                it.handleDrawable = ContextCompat.getDrawable(this, R.drawable.thumb)
                it.fastScrollDirection = RecyclerViewFastScroller.FastScrollDirection.VERTICAL
            }
        }

        applyFastScrollerTrackInsets()

        binding.recyclerview.adapter = binding.recyclerview.adapter   // Force to redraw
    }

    private fun scrollMode(isScroll: Boolean) {
        if (isScroll) {
            snapHelper.attachToRecyclerView(null)
            binding.recyclerview.layoutManager = LinearLayoutManager(this)
        } else {
            snapHelper.attachToRecyclerView(binding.recyclerview)
            binding.recyclerview.layoutManager = object: LinearLayoutManager(this, HORIZONTAL, isRtl) {
                override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
                    extraLayoutSpace.fill(600)
                }
            }
        }

        (binding.recyclerview.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(currentSpread, 0)
    }

    private fun animateDownloadFAB(animate: Boolean) {
        with(binding.downloadFab) {
            if (animate) {
                val icon = AnimatedVectorDrawableCompat.create(context, R.drawable.ic_downloading)

                icon?.registerAnimationCallback(object : Animatable2Compat.AnimationCallback() {
                    override fun onAnimationEnd(drawable: Drawable?) {
                        if (Downloads.state(galleryID) is DownloadState.Complete) // If download is finished, stop animating
                            post {
                                setImageResource(R.drawable.ic_download)
                                labelText = getString(R.string.reader_fab_download_cancel)
                            }
                        else                                                            // Or continue animate
                            post {
                                icon.start()
                                labelText = getString(R.string.reader_fab_download_cancel)
                            }
                    }
                })

                setImageDrawable(icon)
                icon?.start()
            } else {
                setImageResource(R.drawable.ic_download)
                labelText = getString(R.string.reader_fab_download)
            }
        }
    }

    val cameraCallback: (List<Face>) -> Unit = callback@{ faces ->
        binding.eyeCard.dot.let {
            it.visibility = View.VISIBLE
            CoroutineScope(Dispatchers.Main).launch {
                delay(50)
                it.visibility = View.INVISIBLE
            }
        }

        if (faces.size != 1)
            ContextCompat.getDrawable(this, R.drawable.eye_off).let {
                with(binding.eyeCard) {
                    leftEye.setImageDrawable(it)
                    rightEye.setImageDrawable(it)
                }

                return@callback
            }

        val (left, right) = Pair(
            faces[0].rightEyeOpenProbability?.let { it > 0.4 } == true,
            faces[0].leftEyeOpenProbability?.let { it > 0.4 } == true
        )

        with(binding.eyeCard) {
            leftEye.setImageDrawable(
                ContextCompat.getDrawable(
                    leftEye.context,
                    if (left) R.drawable.eye else R.drawable.eye_closed
                )
            )
            rightEye.setImageDrawable(
                ContextCompat.getDrawable(
                    rightEye.context,
                    if (right) R.drawable.eye else R.drawable.eye_closed
                )
            )
        }

        when {
            // Both closed / opened
            !left.xor(right) -> {
                eyeType = null
                eyeTime = 0L
            }
            !left -> {
                if (eyeType != Eye.LEFT) {
                    eyeType = Eye.LEFT
                    eyeTime = System.currentTimeMillis()
                }
            }
            !right -> {
                if (eyeType != Eye.RIGHT) {
                    eyeType = Eye.RIGHT
                    eyeTime = System.currentTimeMillis()
                }
            }
        }

        if (eyeType != null && System.currentTimeMillis() - eyeTime > 100) {
            (binding.recyclerview.layoutManager as LinearLayoutManager).let {
                it.scrollToPositionWithOffset(when(eyeType!!) {
                    Eye.RIGHT -> {
                        if (it.reverseLayout) currentSpread - 1 else currentSpread + 1
                    }
                    Eye.LEFT -> {
                        if (it.reverseLayout) currentSpread + 1 else currentSpread - 1
                    }
                }, 0)
            }

            eyeTime = System.currentTimeMillis() + 500
        }
    }

    private fun toggleCamera() {
        val eyes = binding.eyeCard.root
        when (camera) {
            null -> {
                binding.autoFab.labelText = getString(R.string.reader_fab_auto_cancel)
                binding.autoFab.setImageResource(R.drawable.eye_off_white)
                eyes.apply {
                    visibility = View.VISIBLE
                    TranslateAnimation(0F, 0F, -100F, 0F).apply {
                        duration = 500
                        fillAfter = false
                        interpolator = OvershootInterpolator()
                    }.let { startAnimation(it) }
                }
                startCamera(this, cameraCallback)
                cameraEnabled = true
            }
            else -> {
                binding.autoFab.labelText = getString(R.string.reader_fab_auto)
                binding.autoFab.setImageResource(R.drawable.eye_white)
                eyes.apply {
                    TranslateAnimation(0F, 0F, 0F, -100F).apply {
                        duration = 500
                        fillAfter = false
                        interpolator = AnticipateInterpolator()
                        setAnimationListener(object: Animation.AnimationListener {
                            override fun onAnimationStart(p0: Animation?) {}
                            override fun onAnimationRepeat(p0: Animation?) {}

                            override fun onAnimationEnd(p0: Animation?) {
                                eyes.visibility = View.GONE
                            }
                        })
                    }.let { startAnimation(it) }
                }
                closeCamera()
                cameraEnabled = false
            }
        }
    }
}