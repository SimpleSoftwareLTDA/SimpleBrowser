package com.simplesoftware.browser.activity.main.view.tabs

import android.graphics.Outline
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.tabs.TabsAdapter.TabViewHolder
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.databinding.ViewHorizontalWebtabItemBinding
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.FaviconsPool
import com.simplesoftware.browser.utils.activity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch


class TabsAdapter(private val tabsView: TabsView) : RecyclerView.Adapter<TabViewHolder>() {
    companion object {
        /**
         * For changes of a tab's look: with a payload the item animator keeps the view of the tab,
         * so a focused tab keeps the focus
         */
        const val PAYLOAD_UPDATE = "update"

        internal val OVAL_OUTLINE_PROVIDER = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
    }

    var controller: BrowserController? = null
        set(value) {
            field = value
            onTabListChanged()
        }
    private val tabsCopy =
        ArrayList<BrowserTab>().apply { addAll(controller?.tabsStates ?: emptyList()) }
    /**
     * The previewed tab: the focused one, the current one when the strip is not focused.
     * The tab and not its place, which changes when tabs are closed or moved.
     */
    var previewed: BrowserTab? = null
    var listener: Listener? = null

    interface Listener {
        fun onTitleChanged(index: Int)
        fun onTitleSelected(index: Int)
        fun onAddNewTabSelected()
        /** Down, the Menu key or a long press of OK on the tab, its [view] in the strip */
        fun showTabMenu(tab: BrowserTab, view: View)
    }

    init {
        //tabs keep their views when the list changes, so the focus stays on its tab
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = System.identityHashCode(tabsCopy[position]).toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.view_horizontal_webtab_item, parent, false)
        return TabViewHolder(view)
    }

    override fun onBindViewHolder(holder: TabViewHolder, position: Int) {
        holder.bind(tabsCopy[position], isPayloadUpdate = false)
    }

    override fun onBindViewHolder(holder: TabViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_UPDATE }) {
            holder.bind(tabsCopy[position], isPayloadUpdate = true)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onViewRecycled(holder: TabViewHolder) {
        super.onViewRecycled(holder)
        holder.recycle()
    }

    override fun getItemCount(): Int {
        return tabsCopy.size
    }

    fun onTabListChanged() {
        val tabsDiffUtilCallback =
            TabsDiffUtillCallback(tabsCopy, controller?.tabsStates ?: emptyList())
        val tabsDiffResult = DiffUtil.calculateDiff(tabsDiffUtilCallback)
        tabsCopy.apply { clear() }.addAll(controller?.tabsStates ?: emptyList())
        tabsDiffResult.dispatchUpdatesTo(this)
    }

    inner class TabViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val vb = ViewHorizontalWebtabItemBinding.bind(itemView)
        private var boundTab: BrowserTab? = null
        private var faviconJob: Job? = null
        private var boundFaviconUrl: String? = null

        init {
            vb.ivFavicon.outlineProvider = OVAL_OUTLINE_PROVIDER
            vb.ivFavicon.clipToOutline = true

            //focusing a tab previews it
            vb.root.setOnFocusChangeListener { _, hasFocus ->
                val tabState = boundTab ?: return@setOnFocusChangeListener
                if (hasFocus && previewed != tabState) {
                    previewed = tabState
                    listener?.onTitleChanged(tabState.position)
                }
            }

            //OK switches to it
            vb.root.setOnClickListener {
                val tabState = boundTab ?: return@setOnClickListener
                listener?.onTitleSelected(tabState.position)
            }

            vb.root.setOnLongClickListener {
                val tabState = boundTab ?: return@setOnLongClickListener false
                listener?.showTabMenu(tabState, vb.root)
                true
            }

            vb.root.setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN && keyCode != KeyEvent.KEYCODE_MENU) {
                    return@setOnKeyListener false
                }
                val tabState = boundTab ?: return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    listener?.showTabMenu(tabState, vb.root)
                }
                true
            }
        }

        fun bind(tabState: BrowserTab, isPayloadUpdate: Boolean = false) {
            boundTab = tabState
            vb.root.tag = tabState

            if (vb.tvTitle.text != tabState.title) {
                vb.tvTitle.text = tabState.title
            }
            //the current tab looks selected; the focused one has the focus look
            val isCurrent = tabState == controller?.currentTab?.value
            if (vb.root.isActivated != isCurrent) {
                vb.root.isActivated = isCurrent
            }

            val url = tabState.url
            val urlChanged = boundFaviconUrl != url
            if (url == Config.HOME_PAGE_URL || url == Config.HOME_URL_ALIAS) {
                cancelFaviconJob()
                boundFaviconUrl = url
                if (urlChanged || !isPayloadUpdate) {
                    vb.ivFavicon.setImageResource(R.mipmap.ic_launcher)
                }
                return
            }

            val host = Uri.parse(url).host
            val cached = host?.let { FaviconsPool.cachedBitmap(it) }
            if (cached != null) {
                cancelFaviconJob()
                boundFaviconUrl = url
                if ((vb.ivFavicon.drawable as? BitmapDrawable)?.bitmap !== cached) {
                    vb.ivFavicon.setImageBitmap(cached)
                }
                return
            }

            if (!urlChanged && faviconJob?.isActive == true) return
            if (!urlChanged && isPayloadUpdate) return
            cancelFaviconJob()
            boundFaviconUrl = url
            vb.ivFavicon.setImageResource(R.mipmap.ic_launcher)
            val scope = (itemView.activity as? AppCompatActivity)?.lifecycleScope ?: return
            faviconJob = scope.launch(Dispatchers.Main) {
                val favicon = FaviconsPool.get(url)
                val ts = boundTab ?: return@launch
                if (url != ts.url) return@launch
                if (favicon != null) {
                    vb.ivFavicon.setImageBitmap(favicon)
                }
            }
        }

        fun recycle() {
            cancelFaviconJob()
            boundTab = null
            boundFaviconUrl = null
        }

        private fun cancelFaviconJob() {
            faviconJob?.cancel()
            faviconJob = null
        }
    }
}
