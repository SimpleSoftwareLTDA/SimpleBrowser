package com.simplesoftware.browser.activity.main.view

import android.content.Context
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.VideoModeController
import com.simplesoftware.browser.databinding.ViewVideoOsdBinding
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The seek bar of the video mode ([VideoModeController.Osd]): play or pause, the position (where a seek goes,
 * with its distance), the progress and the duration. While the video plays the position goes on by itself.
 * A video without a duration (a live stream, or a page that tells no position) shows only the distance of a seek.
 */
class VideoOsdView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs) {
    private val vb = ViewVideoOsdBinding.inflate(LayoutInflater.from(context), this)
    private var osd: VideoModeController.Osd? = null
    private var lastPlaying: Boolean? = null
    private var lastDeltaSec: Long? = null
    private var lastPositionSec: Long? = null
    private var lastDurationSec: Long? = null

    private val tick = object : Runnable {
        override fun run() {
            bind()
            if (osd?.let { it.media.playing && it.seekTarget == null && it.media.duration != null } == true) {
                postDelayed(this, TICK_MS)
            }
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundResource(R.drawable.ds_toast_bg)
        val padding = resources.getDimensionPixelSize(R.dimen.video_osd_padding)
        setPadding(padding, padding, padding, padding)
    }

    /** Shows [osd], or hides the bar when null */
    fun render(osd: VideoModeController.Osd?) {
        this.osd = osd
        removeCallbacks(tick)
        if (osd == null) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        tick.run()
    }

    private fun bind() {
        val osd = osd ?: return
        val media = osd.media
        val duration = media.duration
        vb.llHint.isVisible = osd.hint != null
        vb.tvHint.text = osd.hint
        if (lastPlaying != media.playing) {
            lastPlaying = media.playing
            vb.ivState.setImageResource(if (media.playing) R.drawable.ic_play else R.drawable.ic_pause)
        }
        val delta = osd.seekDelta
        val showDelta = delta != null && abs(delta) >= 0.5
        vb.tvDelta.isVisible = showDelta
        if (delta != null) {
            val deltaSec = delta.roundToLong()
            if (deltaSec != lastDeltaSec) {
                lastDeltaSec = deltaSec
                vb.tvDelta.text = (if (delta < 0) "−" else "+") + format(abs(delta))
            }
        }
        vb.tvPosition.isVisible = duration != null
        vb.vProgress.isVisible = duration != null
        vb.tvDuration.isVisible = duration != null
        if (duration == null) return
        val now = SystemClock.elapsedRealtime()
        val position = osd.seekTarget ?: media.positionAt(now)
        val positionSec = position.roundToLong()
        if (positionSec != lastPositionSec) {
            lastPositionSec = positionSec
            vb.tvPosition.text = format(position)
        }
        val durationSec = duration.roundToLong()
        if (durationSec != lastDurationSec) {
            lastDurationSec = durationSec
            vb.tvDuration.text = format(duration)
        }
        vb.vProgress.setProgress((position / duration).toFloat(),
            if (osd.seekTarget != null) (media.positionAt(now) / duration).toFloat() else null)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TICK_MS = 250L

        private fun format(seconds: Double): String = DateUtils.formatElapsedTime(seconds.roundToLong())
    }
}
