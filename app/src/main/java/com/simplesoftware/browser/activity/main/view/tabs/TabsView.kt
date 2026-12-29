package com.simplesoftware.browser.activity.main.view.tabs

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.tabs.TabsAdapter.Listener
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.databinding.ViewTabsBinding
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.utils.observable.ObservableList

/**
 * The tab strip of the TV bar: focusing a tab previews it, OK switches to it.
 */
class TabsView @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

  private var vb = ViewTabsBinding.inflate(LayoutInflater.from(context), this)

  val tabsRecyclerView: RecyclerView get() = vb.rvTabs

  private lateinit var controller: BrowserController
  private val adapter: TabsAdapter = TabsAdapter(this)
  /** The place of the previewed tab, -1 if there is none */
  var current: Int
    get() = controller.tabsStates.indexOf(adapter.previewed)
    set(value) {
      adapter.previewed = controller.tabsStates.getOrNull(value)
    }
  var listener: Listener? by adapter::listener
  /** The tab shown as the current one */
  private var activeTab: BrowserTab? = null
  /** Last active tab synced into the adapter while visible */
  private var syncedActiveTab: BrowserTab? = null
  private var listDirty = false
  private var selectionDirty = false
  private val updatedTabsWhileHidden = HashSet<BrowserTab>()

  init {
      init()
  }

  fun init() {
    if (isInEditMode) return
    controller = ActiveModelsRepository.get(BrowserController::class, context)
    vb.rvTabs.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
    //neighbour tabs share their border
    val overlap = resources.getDimensionPixelSize(R.dimen.ds_border_hairline)
    vb.rvTabs.addItemDecoration(object : RecyclerView.ItemDecoration() {
      override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        if (parent.getChildAdapterPosition(view) > 0) outRect.left = -overlap
      }
    })
    vb.btnAdd.setOnClickListener{
      listener?.onAddNewTabSelected()
    }
  }

  override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams =
    MarginLayoutParams(context, attrs)

  override fun generateDefaultLayoutParams(): LayoutParams =
    MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

  override fun generateLayoutParams(p: LayoutParams): LayoutParams =
    if (p is MarginLayoutParams) MarginLayoutParams(p) else MarginLayoutParams(p)

  override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val horizPad = paddingLeft + paddingRight
    val vertPad = paddingTop + paddingBottom

    val btnAdd = vb.btnAdd
    val btnLp = btnAdd.layoutParams as MarginLayoutParams
    val btnGap = btnLp.marginStart + btnLp.marginEnd
    val btnVertMargins = btnLp.topMargin + btnLp.bottomMargin
    btnAdd.measure(
      getChildMeasureSpec(widthMeasureSpec, horizPad + btnGap, btnLp.width),
      getChildMeasureSpec(heightMeasureSpec, vertPad + btnVertMargins, btnLp.height)
    )

    val rvTabs = vb.rvTabs
    val rvLp = rvTabs.layoutParams as MarginLayoutParams
    val widthMode = MeasureSpec.getMode(widthMeasureSpec)
    val rvWidthSpec = if (widthMode == MeasureSpec.UNSPECIFIED) {
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    } else {
      val available = (MeasureSpec.getSize(widthMeasureSpec) - horizPad - btnAdd.measuredWidth - btnGap)
        .coerceAtLeast(0)
      MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST)
    }
    val rvHeightSpec = getChildMeasureSpec(heightMeasureSpec, vertPad, rvLp.height)
    rvTabs.measure(rvWidthSpec, rvHeightSpec)

    val desiredWidth = horizPad + rvTabs.measuredWidth + btnGap + btnAdd.measuredWidth
    val desiredHeight = vertPad + maxOf(rvTabs.measuredHeight, btnAdd.measuredHeight + btnVertMargins)
    setMeasuredDimension(
      resolveSize(desiredWidth, widthMeasureSpec),
      resolveSize(desiredHeight, heightMeasureSpec)
    )
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val rvTabs = vb.rvTabs
    val btnAdd = vb.btnAdd
    val btnLp = btnAdd.layoutParams as MarginLayoutParams
    val rvW = rvTabs.measuredWidth
    val rvH = rvTabs.measuredHeight
    val btnW = btnAdd.measuredWidth
    val btnH = btnAdd.measuredHeight
    val top = paddingTop
    val btnBottom = (b - t) - paddingBottom - btnLp.bottomMargin
    val btnTop = btnBottom - btnH

    if (layoutDirection == LAYOUT_DIRECTION_RTL) {
      val rvRight = (r - l) - paddingRight
      val rvLeft = rvRight - rvW
      rvTabs.layout(rvLeft, top, rvRight, top + rvH)
      val btnRight = rvLeft - btnLp.marginStart
      btnAdd.layout(btnRight - btnW, btnTop, btnRight, btnBottom)
    } else {
      val rvLeft = paddingLeft
      rvTabs.layout(rvLeft, top, rvLeft + rvW, top + rvH)
      val btnLeft = rvLeft + rvW + btnLp.marginStart
      btnAdd.layout(btnLeft, btnTop, btnLeft + btnW, btnBottom)
    }
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (isInEditMode) return
    controller.tabsStates.subscribe(listChangeObserver)
    controller.currentTab.subscribe(currentTabObserver)
    if (isShown) {
      syncAdapterIfShown()
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    if (isInEditMode) return
    controller.tabsStates.unsubscribe(listChangeObserver)
    controller.currentTab.unsubscribe(currentTabObserver)
  }

  /**
   * Gives the focus to the tab (and so previews it). Before a tab is removed the focus moves to its
   * neighbour this way: the strip loses the focus if the focused view is removed.
   */
  fun focusTab(tab: BrowserTab) {
    val index = controller.tabsStates.indexOf(tab)
    if (index == -1) return
    var view: View? = null
    for (i in 0 until vb.rvTabs.childCount) {
      val child = vb.rvTabs.getChildAt(i)
      if (child.tag === tab) {
        view = child
        break
      }
    }
    if (view != null) {
      view.requestFocus()
    } else {
      vb.rvTabs.scrollToPosition(index)
      vb.rvTabs.post { focusTab(tab) }
    }
  }

  override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
    if (gainFocus && childCount > 0) {
      for (i in 0 until vb.rvTabs.childCount) {
        val child = vb.rvTabs.getChildAt(i)
        if (child.tag === adapter.previewed && !child.hasFocus()) {
          child.requestFocus()
        }
      }
    } else {
      super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }
  }

  /** Title or icon of the tab changed */
  fun onTabUpdated(tab: BrowserTab) {
    if (!isShown || adapter.controller == null) {
      updatedTabsWhileHidden += tab
      return
    }
    //the update is delivered asynchronously, the tab may be already closed
    val tabIndex = controller.tabsStates.indexOf(tab)
    if (tabIndex >= 0) {
      adapter.notifyItemChanged(tabIndex, TabsAdapter.PAYLOAD_UPDATE)
    }
  }

  /**
   * Scrolls the strip, if needed, to show the tab at [index] whole. The focused tab keeps its place when
   * tabs move, so a tab it traded places with may be pushed out of view.
   */
  fun scrollToShow(index: Int) {
    val lm = (vb.rvTabs.layoutManager as LinearLayoutManager)
    if (index in 0 until adapter.itemCount &&
      (index < lm.findFirstCompletelyVisibleItemPosition() || index > lm.findLastCompletelyVisibleItemPosition())) {
      vb.rvTabs.smoothScrollToPosition(index)
    }
  }

  /** The previewed tab becomes the current one again (the strip is left without switching) */
  fun resetPreview() {
    val index = controller.tabsStates.indexOf(controller.currentTab.value)
    if (index != -1) {
      current = index
      scrollToSeeCurrentTab()
    }
  }

  override fun onVisibilityChanged(changedView: View, visibility: Int) {
    super.onVisibilityChanged(changedView, visibility)
    if (visibility == View.VISIBLE && isShown && ::controller.isInitialized) {
      syncAdapterIfShown()
      scrollToSeeCurrentTab()
    }
  }

  private fun syncAdapterIfShown() {
    if (!::controller.isInitialized) return
    if (adapter.controller == null) {
      if (controller.tabsStates.isNotEmpty() || vb.rvTabs.adapter == null) {
        adapter.controller = controller
      }
      if (vb.rvTabs.adapter !== adapter) {
        vb.rvTabs.adapter = adapter
      }
      listDirty = false
      selectionDirty = false
      updatedTabsWhileHidden.clear()
      syncedActiveTab = activeTab
      return
    }
    if (vb.rvTabs.adapter !== adapter) {
      vb.rvTabs.adapter = adapter
    }
    if (listDirty) {
      listDirty = false
      adapter.onTabListChanged()
    }
    if (selectionDirty) {
      selectionDirty = false
      val previous = syncedActiveTab
      val next = activeTab
      if (previous != null) {
        val prevIndex = controller.tabsStates.indexOf(previous)
        if (prevIndex != -1) adapter.notifyItemChanged(prevIndex, TabsAdapter.PAYLOAD_UPDATE)
      }
      if (next != null && next !== previous) {
        val nextIndex = controller.tabsStates.indexOf(next)
        if (nextIndex != -1) adapter.notifyItemChanged(nextIndex, TabsAdapter.PAYLOAD_UPDATE)
      }
      syncedActiveTab = next
    }
    if (updatedTabsWhileHidden.isNotEmpty()) {
      for (tab in updatedTabsWhileHidden) {
        val tabIndex = controller.tabsStates.indexOf(tab)
        if (tabIndex >= 0) adapter.notifyItemChanged(tabIndex, TabsAdapter.PAYLOAD_UPDATE)
      }
      updatedTabsWhileHidden.clear()
    }
  }

  private fun scrollToSeeCurrentTab() {
    val pos = current
    if (pos < 0 || !isShown) return
    val lm = (vb.rvTabs.layoutManager as LinearLayoutManager)
    if (pos < lm.findFirstCompletelyVisibleItemPosition() ||
      pos > lm.findLastCompletelyVisibleItemPosition()
    ) {
      vb.rvTabs.scrollToPosition(pos)
    }
  }

  private val listChangeObserver: (ObservableList<BrowserTab>) -> Unit = {
    if (!isShown || adapter.controller == null) {
      listDirty = true
    } else {
      adapter.onTabListChanged()
      scrollToSeeCurrentTab()
    }
  }

  private val currentTabObserver: (value: BrowserTab?) -> Unit = {
    val previous = activeTab
    activeTab = it
    if (it != null && it in controller.tabsStates && adapter.previewed != it) {
      adapter.previewed = it
    }
    if (!isShown || adapter.controller == null) {
      selectionDirty = true
    } else {
      //the previous and the new current tab change their look
      if (previous != null) {
        val prevIndex = controller.tabsStates.indexOf(previous)
        if (prevIndex != -1) adapter.notifyItemChanged(prevIndex, TabsAdapter.PAYLOAD_UPDATE)
      }
      if (it != null && it !== previous) {
        val nextIndex = controller.tabsStates.indexOf(it)
        if (nextIndex != -1) adapter.notifyItemChanged(nextIndex, TabsAdapter.PAYLOAD_UPDATE)
      }
      syncedActiveTab = it
      scrollToSeeCurrentTab()
    }
  }
}
