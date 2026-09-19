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

package xyz.quaver.pupil.adapters

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.drawable.Animatable
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.facebook.drawee.backends.pipeline.Fresco
import com.facebook.drawee.controller.BaseControllerListener
import com.facebook.drawee.drawable.ScalingUtils
import com.facebook.drawee.interfaces.DraweeController
import com.facebook.drawee.view.SimpleDraweeView
import com.facebook.imagepipeline.image.ImageInfo
import com.github.piasy.biv.view.BigImageView
import com.github.piasy.biv.view.ImageShownCallback
import com.github.piasy.biv.view.ImageViewFactory
import kotlinx.coroutines.*
import xyz.quaver.io.FileX
import xyz.quaver.io.util.*
import xyz.quaver.pupil.R
import xyz.quaver.pupil.databinding.ReaderItemBinding
import xyz.quaver.pupil.hitomi.GalleryInfo
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.ui.ReaderActivity
import xyz.quaver.pupil.util.MultipageFit
import xyz.quaver.pupil.util.MultipageOrder
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.ImageProgress
import xyz.quaver.pupil.util.downloader.message
import xyz.quaver.pupil.util.fitsSpread
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

class ReaderAdapter(
    private val activity: ReaderActivity,
    private val galleryID: Int
) : RecyclerView.Adapter<ReaderAdapter.ViewHolder>() {

    enum class FitMode {
        SCREEN,
        FILL
    }

    var galleryInfo: GalleryInfo? = null
        set(value) {
            field = value

            buildSpreads()
        }

    var isFullScreen = false

    var isMultipage = false
        set(value) {
            field = value

            buildSpreads()
        }

    var onItemClickListener : (() -> (Unit))? = null

    var onItemLongClickListener: ((pages: List<Int>) -> Unit)? = null

    val isRtl = when (settings.value.multipageOrder) {
        MultipageOrder.LTR -> false
        MultipageOrder.RTL -> true
        MultipageOrder.AUTO -> settings.value.rtl
    }

    private val isCoverAlone = settings.value.multipageCover

    private val fitMode = when (settings.value.multipageFit) {
        MultipageFit.FILL -> FitMode.FILL
        MultipageFit.SCREEN -> FitMode.SCREEN
    }

    //Pages shown at once
    private var spreads = emptyList<List<Int>>()

    val pageCount: Int
        get() = galleryInfo?.files?.size ?: 0

    fun spreadOf(page: Int) = spreads.indexOfFirst { it.contains(page) }

    fun pageOf(spread: Int) = spreads.getOrNull(spread)?.first() ?: spread

    fun lastPageOf(spread: Int) = spreads.getOrNull(spread)?.last() ?: spread

    //Both are touched from the main thread only
    private val merging = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()

    //One image, so the spread zooms as one
    private fun mergedImage(position: Int, pages: List<Int>, images: List<FileX>): Uri? {
        val name = pages.joinToString("-", "spread-", ".webp")
        val file = cache!!.cacheFolder.getChild(name)

        if (file.exists())
            return file.uri

        if (failed.contains(name))      //Falls back to a single page rather than retrying forever
            return images.first().uri

        if (merging.add(name))
            CoroutineScope(Dispatchers.IO).launch {
                val merged = kotlin.runCatching { merge(pages, name, file) }.isSuccess

                launch(Dispatchers.Main) {
                    merging.remove(name)

                    if (!merged)
                        failed.add(name)

                    notifyItemChanged(position)
                }
            }

        return null
    }

    @Suppress("BlockingMethodInNonBlockingContext")
    private fun merge(pages: List<Int>, name: String, target: FileX) {
        val uris = pages.map { cache!!.getImage(it)?.uri ?: throw IOException("Page $it is missing") }

        //The served image is smaller than the gallery says, so measure it
        val bounds = uris.map { uri ->
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                activity.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, this) }
            }
        }

        //Caps the merged size, however large the source is
        var sample = 1
        while (bounds.sumOf { it.outWidth/sample } * bounds.maxOf { it.outHeight/sample } > 12000000)
            sample *= 2

        val width = bounds.sumOf { it.outWidth/sample }
        val height = bounds.maxOf { it.outHeight/sample }

        if (width <= 0 || height <= 0)
            throw IOException("Gallery $galleryID has no size for pages $name")

        //Colour depth gives way before resolution does
        val config =
            if (width*height > 6000000) Bitmap.Config.RGB_565
            else Bitmap.Config.ARGB_8888

        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = config
        }

        val merged = Bitmap.createBitmap(width, height, config)

        try {
            val canvas = Canvas(merged)
            var left = 0

            //One page at a time keeps the spread out of memory twice
            uris.forEachIndexed { i, uri ->
                val bitmap = activity.contentResolver.openInputStream(uri).use {
                    BitmapFactory.decodeStream(it, null, options)
                } ?: throw IOException("Page ${pages[i]} could not be read")

                try {
                    //Pages of unequal height meet on their middle
                    canvas.drawBitmap(bitmap, left.toFloat(), ((height - bitmap.height)/2).toFloat(), null)
                    left += bitmap.width
                } finally {
                    bitmap.recycle()
                }
            }

            //Moved in whole, so a half written file is never read
            val temp = cache!!.cacheFolder.getChild("$name.tmp")

            if (!temp.exists())
                temp.createNewFile()

            val stream = temp.outputStream() ?: throw IOException("Could not write $name")

            stream.use { merged.compress(Bitmap.CompressFormat.WEBP, 90, it) }

            if (!temp.renameTo(target))
                throw IOException("Could not move $name into the cache")
        } finally {
            merged.recycle()
        }
    }

    private fun buildSpreads() {
        val files = galleryInfo?.files

        spreads = when {
            files == null -> emptyList()
            !isMultipage -> files.indices.map { listOf(it) }
            else -> mutableListOf<List<Int>>().apply {
                var page = if (isCoverAlone && files.isNotEmpty()) {
                    add(listOf(0))
                    1
                } else 0

                while (page < files.size) {
                    if (page+1 < files.size && files[page].fitsSpread && files[page+1].fitsSpread) {
                        add(listOf(page, page+1))
                        page += 2
                    } else {    //Landscape and strip pages go alone
                        add(listOf(page))
                        page++
                    }
                }
            }
        }
    }

    inner class ViewHolder(private val binding: ReaderItemBinding) : RecyclerView.ViewHolder(binding.root) {
        private var pages = emptyList<Int>()

        init {
            with (binding.image) {
                setImageViewFactory(FrescoImageViewFactory().apply {
                    updateView = { imageInfo ->
                        if (!isMultipage)
                            binding.image.updateLayoutParams<ConstraintLayout.LayoutParams> {
                                dimensionRatio = "${imageInfo.width}:${imageInfo.height}"
                            }
                    }
                })
                setImageShownCallback(object : ImageShownCallback {
                    override fun onMainImageShown() {
                        binding.image.mainView.let { v ->
                            when (v) {
                                is SubsamplingScaleImageView -> {
                                    if (!isFullScreen && !isMultipage) binding.image.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT

                                    //Not measured yet, so fit through the scale type
                                    binding.image.setInitScaleType(
                                        if (isMultipage && fitMode == FitMode.FILL) BigImageView.INIT_SCALE_TYPE_CENTER_CROP
                                        else BigImageView.INIT_SCALE_TYPE_FIT_CENTER
                                    )

                                    //A spread starts smaller, so it needs the headroom
                                    if (isMultipage) {
                                        v.setMaxScale(4F)
                                        v.setDoubleTapZoomScale(2F)
                                    }
                                }
                            }
                        }
                    }

                    override fun onThumbnailShown() {}
                })

                setFailureImage(ContextCompat.getDrawable(itemView.context, R.drawable.image_broken_variant))
                setOnClickListener {
                    onItemClickListener?.invoke()
                }
                setOnLongClickListener {
                    onItemLongClickListener?.invoke(pages)
                    onItemLongClickListener != null
                }
            }

            binding.root.setOnClickListener {
                onItemClickListener?.invoke()
            }
        }

        fun bind(position: Int) {
            if (cache == null)
                cache = Cache.getInstance(itemView.context, galleryID)

            val files = galleryInfo!!.files
            pages = spreads[position]

            //RTL flips the spread
            val order = if (isRtl) pages.asReversed() else pages

            val spreadWidth = order.sumOf { files[it].width }
            val spreadHeight = order.maxOf { files[it].height }

            if (!isFullScreen) {
                binding.root.setBackgroundResource(R.drawable.reader_item_boundary)
                binding.root.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                binding.root.layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                binding.root.background = null
            }

            binding.image.updateLayoutParams<ConstraintLayout.LayoutParams> {
                width = ConstraintLayout.LayoutParams.MATCH_PARENT
                height = if (isFullScreen) ConstraintLayout.LayoutParams.MATCH_PARENT else 0
                dimensionRatio = if (isFullScreen) null else "$spreadWidth:$spreadHeight"
            }

            binding.readerIndex.text = pages.joinToString("-") { (it+1).toString() }

            val images = order.map { cache!!.getImage(it) }
            val progress = order.map { Downloads.imageProgress(galleryID, it) }

            val image =
                if (progress.all { it is ImageProgress.Complete } && images.all { it != null })
                    if (order.size == 1) images.first()!!.uri
                    else mergedImage(position, order, images.map { it!! })
                else
                    null

            // A page that is not coming says so rather than sitting behind a progress
            // bar that will never move.
            val failure = progress.filterIsInstance<ImageProgress.Failed>().minOfOrNull { it.reason }

            // The group sets the views it holds, so the progress bar is put back
            // after it rather than before.
            if (image != null) {
                binding.progressGroup.visibility = View.INVISIBLE
                binding.readerItemError.visibility = View.GONE
                binding.image.showImage(image)
            } else {
                binding.progressGroup.visibility = View.VISIBLE

                if (failure != null) {
                    binding.readerItemProgressbar.visibility = View.INVISIBLE
                    binding.readerItemError.visibility = View.VISIBLE
                    binding.readerItemError.setText(failure.message())
                } else {
                    binding.readerItemProgressbar.visibility = View.VISIBLE
                    binding.readerItemError.visibility = View.GONE
                    binding.readerItemProgressbar.progress =
                        progress.minOf {
                            when (it) {
                                is ImageProgress.Complete -> 100
                                is ImageProgress.Downloading -> (it.fraction * 100).roundToInt()
                                is ImageProgress.Failed -> 0
                                null -> 0
                            }
                        }
                }

                clear()

                // A page that failed keeps looking too: a retry puts it back on its
                // way, and nothing else would tell this item about it.
                CoroutineScope(Dispatchers.Main).launch {
                    delay(1000)
                    notifyItemChanged(position)
                }
            }
        }

        fun clear() {
            binding.image.mainView.let {
                when (it) {
                    is SubsamplingScaleImageView ->
                        it.recycle()
                    is SimpleDraweeView ->
                        it.controller = null
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(ReaderItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    private var cache: Cache? = null
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(position)
    }

    override fun getItemCount() = spreads.size

    override fun onViewRecycled(holder: ViewHolder) {
        holder.clear()
    }

}

class FrescoImageViewFactory : ImageViewFactory() {
    var updateView: ((ImageInfo) -> Unit)? = null

    override fun createAnimatedImageView(
        context: Context, imageType: Int,
        initScaleType: Int
    ): View {
        val view = SimpleDraweeView(context)
        view.hierarchy.actualImageScaleType = scaleType(initScaleType)
        return view
    }

    override fun loadAnimatedContent(
        view: View, imageType: Int,
        imageFile: File
    ) {
        if (view is SimpleDraweeView) {
            val controller: DraweeController = Fresco.newDraweeControllerBuilder()
                .setUri(Uri.parse("file://" + imageFile.absolutePath))
                .setAutoPlayAnimations(true)
                .setControllerListener(object: BaseControllerListener<ImageInfo>() {
                    override fun onIntermediateImageSet(id: String?, imageInfo: ImageInfo?) {
                        imageInfo?.let { updateView?.invoke(it) }
                    }

                    override fun onFinalImageSet(id: String?, imageInfo: ImageInfo?, animatable: Animatable?) {
                        imageInfo?.let { updateView?.invoke(it) }
                    }
                })
                .build()
            view.controller = controller
        }
    }

    override fun createThumbnailView(
        context: Context,
        scaleType: ImageView.ScaleType, willLoadFromNetwork: Boolean
    ): View {
        return if (willLoadFromNetwork) {
            val thumbnailView = SimpleDraweeView(context)
            thumbnailView.hierarchy.actualImageScaleType = scaleType(scaleType)
            thumbnailView
        } else {
            super.createThumbnailView(context, scaleType, false)
        }
    }

    override fun loadThumbnailContent(view: View, thumbnail: Uri) {
        if (view is SimpleDraweeView) {
            val controller: DraweeController = Fresco.newDraweeControllerBuilder()
                .setUri(thumbnail)
                .build()
            view.controller = controller
        }
    }

    private fun scaleType(value: Int): ScalingUtils.ScaleType {
        return when (value) {
            BigImageView.INIT_SCALE_TYPE_CENTER -> ScalingUtils.ScaleType.CENTER
            BigImageView.INIT_SCALE_TYPE_CENTER_CROP -> ScalingUtils.ScaleType.CENTER_CROP
            BigImageView.INIT_SCALE_TYPE_CENTER_INSIDE -> ScalingUtils.ScaleType.CENTER_INSIDE
            BigImageView.INIT_SCALE_TYPE_FIT_END -> ScalingUtils.ScaleType.FIT_END
            BigImageView.INIT_SCALE_TYPE_FIT_START -> ScalingUtils.ScaleType.FIT_START
            BigImageView.INIT_SCALE_TYPE_FIT_XY -> ScalingUtils.ScaleType.FIT_XY
            BigImageView.INIT_SCALE_TYPE_FIT_CENTER -> ScalingUtils.ScaleType.FIT_CENTER
            else -> ScalingUtils.ScaleType.FIT_CENTER
        }
    }

    private fun scaleType(scaleType: ImageView.ScaleType): ScalingUtils.ScaleType {
        return when (scaleType) {
            ImageView.ScaleType.CENTER -> ScalingUtils.ScaleType.CENTER
            ImageView.ScaleType.CENTER_CROP -> ScalingUtils.ScaleType.CENTER_CROP
            ImageView.ScaleType.CENTER_INSIDE -> ScalingUtils.ScaleType.CENTER_INSIDE
            ImageView.ScaleType.FIT_END -> ScalingUtils.ScaleType.FIT_END
            ImageView.ScaleType.FIT_START -> ScalingUtils.ScaleType.FIT_START
            ImageView.ScaleType.FIT_XY -> ScalingUtils.ScaleType.FIT_XY
            ImageView.ScaleType.FIT_CENTER -> ScalingUtils.ScaleType.FIT_CENTER
            else -> ScalingUtils.ScaleType.FIT_CENTER
        }
    }
}