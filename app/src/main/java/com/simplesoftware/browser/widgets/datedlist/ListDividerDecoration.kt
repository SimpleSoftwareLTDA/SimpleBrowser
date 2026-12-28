package com.simplesoftware.browser.widgets.datedlist

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.annotation.AttrRes
import androidx.annotation.DimenRes
import androidx.recyclerview.widget.RecyclerView
import com.simplesoftware.browser.R
import com.simplesoftware.browser.utils.themeColor

/**
 * A divider under each row but the last one, like the dividers of a ListView, of the color [colorAttr]
 * and the height [heightRes]
 */
class ListDividerDecoration(
    private val recyclerView: RecyclerView, adapter: RecyclerView.Adapter<*>,
    @AttrRes colorAttr: Int = R.attr.tbColorDivider, @DimenRes heightRes: Int = R.dimen.list_divider_height
) : RecyclerView.ItemDecoration() {
    private val paint = Paint().apply { color = recyclerView.context.themeColor(colorAttr) }
    private val height = recyclerView.resources.getDimensionPixelSize(heightRes)
    private var lastItemCount = adapter.itemCount

    init {
        //only invalidate when the row that holds the last position (no divider) could have changed
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() {
                lastItemCount = adapter.itemCount
                invalidate()
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                val prevCount = lastItemCount
                lastItemCount = adapter.itemCount
                if (prevCount == 0 || positionStart >= prevCount) invalidate()
            }

            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                val prevCount = lastItemCount
                lastItemCount = adapter.itemCount
                if (positionStart + itemCount >= prevCount) invalidate()
            }

            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
                val count = adapter.itemCount
                lastItemCount = count
                if (fromPosition + itemCount >= count || toPosition + itemCount >= count) invalidate()
            }
        })
    }

    private fun invalidate() {
        if (!recyclerView.isComputingLayout) recyclerView.invalidateItemDecorations()
    }

    private fun hasDivider(parent: RecyclerView, view: View): Boolean {
        val position = parent.getChildAdapterPosition(view)
        return position != RecyclerView.NO_POSITION && position < (parent.adapter?.itemCount ?: 0) - 1
    }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        outRect.set(0, 0, 0, if (hasDivider(parent, view)) height else 0)
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (!hasDivider(parent, child)) continue
            val top = child.bottom + child.translationY
            c.drawRect(parent.paddingLeft.toFloat(), top, (parent.width - parent.paddingRight).toFloat(), top + height, paint)
        }
    }
}
