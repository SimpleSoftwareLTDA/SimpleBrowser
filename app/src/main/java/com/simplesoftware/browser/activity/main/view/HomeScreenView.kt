package com.simplesoftware.browser.activity.main.view

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Rect
import android.net.Uri
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.activity.main.BookmarksNavigator
import com.simplesoftware.browser.activity.main.SettingsModel
import com.simplesoftware.browser.activity.main.dialogs.favorites.FavoriteEditorDialog
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.databinding.ViewHomeScreenBinding
import com.simplesoftware.browser.databinding.ViewHomeTileAddBinding
import com.simplesoftware.browser.databinding.ViewHomeTileBinding
import com.simplesoftware.browser.model.FavoriteItem
import com.simplesoftware.browser.model.HomePageLink
import com.simplesoftware.browser.singleton.FaviconsPool
import com.simplesoftware.browser.utils.Utils
import com.simplesoftware.browser.utils.observable.ValueObserver
import com.simplesoftware.browser.utils.themeColor
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The native built-in home screen shared by [com.simplesoftware.browser.activity.main.TvShell] and
 * [com.simplesoftware.browser.activity.main.PhoneShell]. Renders using the design-system theme tokens
 * (`tbColorDs*`), supports light/dark themes, D-pad focus and touch, dynamic bookmark counts, and
 * favicons from [FaviconsPool] without creating a WebView or fetching remote HTML/JS.
 */
class HomeScreenView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    interface Callback {
        fun openUrl(url: String)
        fun openInNewTab(url: String)
        fun search(text: String)
        fun startVoiceSearch()
    }

    private sealed interface TileItem {
        val stableKey: String

        data class Link(val link: HomePageLink, val index: Int) : TileItem {
            override val stableKey: String get() = link.stableKey
        }

        data object AddShortcut : TileItem {
            override val stableKey: String get() = "add_shortcut"
        }
    }

    private val vb = ViewHomeScreenBinding.inflate(LayoutInflater.from(context), this)
    private val adapter = TilesAdapter()
    private val layoutManager = GridLayoutManager(context, DEFAULT_TV_SPANS)
    private val config = AppContext.provideConfig()
    private val isFireTv = Utils.isFireTV(context)
    private val tileGap = resources.getDimensionPixelSize(R.dimen.ds_home_tile_gap)
    private val minTileWidthTv = resources.getDimensionPixelSize(R.dimen.ds_home_tile_min_width)
    private val minTileWidthCompact = resources.getDimensionPixelSize(R.dimen.ds_home_tile_min_width_compact)
    private val maxContentWidth = resources.getDimensionPixelSize(R.dimen.ds_home_max_width)
    private val iconPadding = resources.getDimensionPixelSize(R.dimen.ds_home_tile_icon_padding)
    private val iconRadius = resources.getDimension(R.dimen.ds_radius_control)
    private val iconOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, iconRadius)
        }
    }

    private var callback: Callback? = null
    private var controller: BrowserController? = null
    private var settingsModel: SettingsModel? = null
    private var activity: AppCompatActivity? = null
    private var compact = false
    private var currentLinks: List<HomePageLink> = emptyList()
    private var lastRenderedMode: Config.HomePageLinksMode? = null
    private var lastRenderedLinks: List<HomePageLink>? = null
    private var searchObserver: ValueObserver<String>? = null
    private var linksCollectionJob: Job? = null

    init {
        setBackgroundColor(context.themeColor(R.attr.tbColorDsBgPage))
        isClickable = true
        vb.rvTiles.layoutManager = layoutManager
        vb.rvTiles.adapter = adapter
        vb.rvTiles.itemAnimator = null
        vb.rvTiles.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val half = tileGap / 2
                outRect.set(half, half, half, half)
            }
        })
        vb.rvTiles.setPadding(-tileGap / 2, 0, -tileGap / 2, 0)

        vb.llEngine.setOnClickListener { showSearchEnginePicker() }
        vb.etSearch.doAfterTextChanged { updateSearchAction() }
        vb.etSearch.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || enter) {
                submitSearch()
                true
            } else false
        }
        vb.ibSearchAction.setOnClickListener {
            if (shouldSearchInsteadOfVoice()) {
                submitSearch()
            } else {
                hideKeyboard()
                callback?.startVoiceSearch()
            }
        }
        updateEngineIcon()
        updateSearchAction()
    }

    fun attach(
        activity: AppCompatActivity,
        controller: BrowserController,
        settingsModel: SettingsModel,
        compact: Boolean,
        callback: Callback
    ) {
        this.activity = activity
        this.controller = controller
        this.settingsModel = settingsModel
        this.compact = compact
        this.callback = callback
        applyLayoutMode()
        updateEngineIcon()

        searchObserver?.let { config.searchEngineURL.unsubscribe(it) }
        val observer: ValueObserver<String> = { updateEngineIcon() }
        searchObserver = observer
        config.searchEngineURL.subscribe(activity.lifecycle, notifyOnSubscribe = false, observer = observer)

        if (isVisible) startLinksCollection() else stopLinksCollection()
    }

    private fun startLinksCollection() {
        val owner = activity ?: return
        val ctrl = controller ?: return
        if (linksCollectionJob?.isActive == true) return
        linksCollectionJob = owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ctrl.homePageLinks.links.collect { renderLinks(it) }
            }
        }
    }

    private fun stopLinksCollection() {
        linksCollectionJob?.cancel()
        linksCollectionJob = null
    }

    override fun onDetachedFromWindow() {
        stopLinksCollection()
        searchObserver?.let { config.searchEngineURL.unsubscribe(it) }
        searchObserver = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGridSpans(w)
    }

    /** Refreshes mode-dependent UI and clears stale search text whenever the home screen becomes visible. */
    fun onShown() {
        updateEngineIcon()
        updateSearchAction()
        startLinksCollection()
    }

    fun onHidden() {
        stopLinksCollection()
        hideKeyboard()
        if (!vb.etSearch.text.isNullOrEmpty()) {
            vb.etSearch.setText("")
        }
        vb.etSearch.clearFocus()
    }

    /**
     * Gives focus to the first shortcut tile when available (avoiding an automatic soft keyboard pop-up on TV),
     * otherwise to the search engine selector button.
     */
    fun focusDefault(): Boolean {
        val first = vb.rvTiles.findViewHolderForAdapterPosition(0)?.itemView
        if (first != null && first.requestFocus()) return true
        if ((vb.rvTiles.adapter?.itemCount ?: 0) > 0) {
            vb.rvTiles.post {
                val holder = vb.rvTiles.findViewHolderForAdapterPosition(0)?.itemView
                if (holder == null || !holder.requestFocus()) {
                    if (!vb.llEngine.requestFocus()) {
                        requestFocus()
                    }
                }
            }
            return true
        }
        if (vb.llEngine.requestFocus()) return true
        return requestFocus()
    }

    private fun applyLayoutMode() {
        val padH = resources.getDimensionPixelSize(
            if (compact) R.dimen.ds_home_padding_horizontal_compact else R.dimen.ds_home_padding_horizontal
        )
        val padTop = resources.getDimensionPixelSize(
            if (compact) R.dimen.ds_home_padding_top_compact else R.dimen.ds_home_padding_top
        )
        val padBottom = resources.getDimensionPixelSize(R.dimen.ds_home_padding_bottom)
        (vb.llContent.parent as? View)?.setPadding(padH, padTop, padH, padBottom)

        vb.ivLogo.layoutParams = vb.ivLogo.layoutParams.apply {
            width = resources.getDimensionPixelSize(if (compact) R.dimen.ds_home_logo_width_compact else R.dimen.ds_home_logo_width)
            height = resources.getDimensionPixelSize(if (compact) R.dimen.ds_home_logo_height_compact else R.dimen.ds_home_logo_height)
        }
        vb.llSearchBox.layoutParams = (vb.llSearchBox.layoutParams as MarginLayoutParams).apply {
            height = resources.getDimensionPixelSize(if (compact) R.dimen.ds_home_search_height_compact else R.dimen.ds_home_search_height)
            topMargin = resources.getDimensionPixelSize(if (compact) R.dimen.ds_home_search_margin_top_compact else R.dimen.ds_home_search_margin_top)
        }
        vb.tvSectionTitle.layoutParams = (vb.tvSectionTitle.layoutParams as MarginLayoutParams).apply {
            topMargin = resources.getDimensionPixelSize(if (compact) R.dimen.ds_home_section_margin_top_compact else R.dimen.ds_home_section_margin_top)
        }
        vb.llContent.layoutParams = (vb.llContent.layoutParams as FrameLayout.LayoutParams).apply {
            width = LayoutParams.MATCH_PARENT
        }
        if (width > 0) updateGridSpans(width)
    }

    private fun updateGridSpans(totalWidth: Int) {
        val container = vb.llContent.parent as? View
        val availableWidth = (totalWidth - (container?.paddingLeft ?: 0) - (container?.paddingRight ?: 0))
            .coerceAtLeast(0)
        val targetContentWidth = if (!compact && availableWidth > maxContentWidth) maxContentWidth else availableWidth
        val contentLp = vb.llContent.layoutParams
        if (contentLp.width != targetContentWidth && targetContentWidth > 0) {
            contentLp.width = targetContentWidth
            vb.llContent.layoutParams = contentLp
        }
        val minWidth = if (compact) minTileWidthCompact else minTileWidthTv
        val spans = (targetContentWidth / minWidth).coerceIn(MIN_SPANS, MAX_SPANS)
        if (layoutManager.spanCount != spans) {
            post { layoutManager.spanCount = spans }
        }
    }

    private fun renderLinks(links: List<HomePageLink>) {
        val mode = config.homePageLinksMode
        if (mode == lastRenderedMode && links == lastRenderedLinks) return
        lastRenderedMode = mode
        lastRenderedLinks = links
        currentLinks = links
        val modeTitles = resources.getStringArray(R.array.home_page_links_modes)
        vb.tvSectionTitle.text = modeTitles.getOrElse(mode.ordinal) { context.getString(R.string.bookmarks) }
        val items = ArrayList<TileItem>(links.size + 1)
        links.forEachIndexed { index, link -> items += TileItem.Link(link, index) }
        if (mode == Config.HomePageLinksMode.BOOKMARKS) {
            items += TileItem.AddShortcut
        }
        adapter.submit(items, mode)
        vb.tvEmpty.isVisible = mode != Config.HomePageLinksMode.BOOKMARKS && links.isEmpty()
    }

    private fun shouldSearchInsteadOfVoice(): Boolean =
        isFireTv || !vb.etSearch.text.isNullOrBlank()

    private fun updateSearchAction() {
        val searchMode = shouldSearchInsteadOfVoice()
        if (searchMode) {
            vb.ibSearchAction.setImageResource(R.drawable.ic_search)
            ImageViewCompat.setImageTintList(vb.ibSearchAction, ColorStateList.valueOf(context.themeColor(R.attr.tbColorDsIcon)))
            vb.ibSearchAction.contentDescription = context.getString(R.string.home_search_action)
        } else {
            vb.ibSearchAction.setImageResource(R.drawable.ic_voice_search)
            ImageViewCompat.setImageTintList(vb.ibSearchAction, ColorStateList.valueOf(context.themeColor(R.attr.tbColorDsAccent)))
            vb.ibSearchAction.contentDescription = context.getString(R.string.voice_search)
        }
    }

    private fun submitSearch() {
        val query = vb.etSearch.text?.toString()?.trim() ?: ""
        if (query.isEmpty()) return
        hideKeyboard()
        vb.etSearch.setText("")
        callback?.search(query)
    }

    private fun updateEngineIcon() {
        vb.ivEngine.setImageResource(engineIconRes(config.guessSearchEngineName()))
    }

    private fun showSearchEnginePicker() {
        val currentIndex = Config.SearchEnginesNames.indexOf(config.guessSearchEngineName()).coerceAtLeast(0)
        AlertDialog.Builder(context)
            .setTitle(R.string.home_search_engine)
            .setSingleChoiceItems(Config.SearchEnginesTitles, currentIndex) { dialog, which ->
                dialog.dismiss()
                if (which == Config.SearchEnginesURLs.lastIndex) {
                    showCustomSearchEngineDialog()
                } else {
                    settingsModel?.setSearchEngineURL(Config.SearchEnginesURLs[which])
                    updateEngineIcon()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showCustomSearchEngineDialog() {
        val input = EditText(context).apply {
            setBackgroundResource(R.drawable.ds_address_field_bg)
            setTextColor(context.themeColor(R.attr.tbColorDsInk))
            setHintTextColor(context.themeColor(R.attr.tbColorDsInkFaint))
            hint = context.getString(R.string.home_custom_search_hint)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            val pad = resources.getDimensionPixelSize(R.dimen.ds_panel_field_padding)
            setPadding(pad, pad, pad, pad)
            val current = config.searchEngineURL.value
            if (current !in Config.SearchEnginesURLs) setText(current)
        }
        val wrapper = FrameLayout(context).apply {
            val padH = resources.getDimensionPixelSize(R.dimen.ds_panel_form_padding)
            val padV = resources.getDimensionPixelSize(R.dimen.ds_panel_field_gap)
            setPadding(padH, padV, padH, 0)
            addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.home_custom_search_title)
            .setView(wrapper)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        val submitCustom = {
            val url = input.text?.toString()?.trim() ?: ""
            if (!isValidSearchTemplate(url)) {
                input.error = context.getString(R.string.home_invalid_url)
                input.requestFocus()
            } else {
                settingsModel?.setSearchEngineURL(url)
                updateEngineIcon()
                dialog.dismiss()
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitCustom()
                true
            } else false
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submitCustom() }
            input.requestFocus()
            input.setSelection(input.length())
        }
        dialog.show()
    }

    private fun openAddBookmarkDialog() {
        val controller = controller ?: return
        val newItem = FavoriteItem().apply { homePageBookmark = true }
        FavoriteEditorDialog(context, object : FavoriteEditorDialog.Callback {
            override fun onDone(item: FavoriteItem) {
                controller.modelScope.launch { controller.homePageLinks.onBookmarkEdited(item) }
            }
        }, newItem).show()
    }

    private fun showTileOptions(link: HomePageLink, index: Int) {
        val controller = controller ?: return
        val mode = config.homePageLinksMode
        val title = link.title.ifBlank { BookmarksNavigator.hostOf(link.url) }.ifBlank { link.url }
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        labels += context.getString(R.string.open_in_new_tab)
        actions += { callback?.openInNewTab(link.url) }

        val favoriteId = link.favoriteId
        if (mode == Config.HomePageLinksMode.BOOKMARKS && favoriteId != null) {
            labels += context.getString(R.string.edit)
            actions += {
                activity?.lifecycleScope?.launch {
                    val saved = SimpleBrowser.container.data.favorites.get(favoriteId) ?: return@launch
                    FavoriteEditorDialog(context, object : FavoriteEditorDialog.Callback {
                        override fun onDone(item: FavoriteItem) {
                            controller.modelScope.launch { controller.homePageLinks.onBookmarkEdited(item) }
                        }
                    }, saved).show()
                }
            }
            if (index > 0) {
                labels += context.getString(R.string.home_move_earlier)
                actions += { controller.modelScope.launch { controller.homePageLinks.move(link, -1) } }
            }
            if (index < currentLinks.lastIndex) {
                labels += context.getString(R.string.home_move_later)
                actions += { controller.modelScope.launch { controller.homePageLinks.move(link, 1) } }
            }
            labels += context.getString(R.string.delete)
            actions += { controller.modelScope.launch { controller.homePageLinks.remove(link) } }
        }

        AlertDialog.Builder(context)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    private inner class TilesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<TileItem> = emptyList()
        private var mode: Config.HomePageLinksMode = Config.HomePageLinksMode.BOOKMARKS

        fun submit(newItems: List<TileItem>, newMode: Config.HomePageLinksMode) {
            val modeChanged = newMode != mode
            val oldItems = items
            mode = newMode
            items = newItems
            if (modeChanged) {
                notifyDataSetChanged()
                return
            }
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = oldItems.size
                override fun getNewListSize() = newItems.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int) =
                    oldItems[oldPos].stableKey == newItems[newPos].stableKey
                override fun areContentsTheSame(oldPos: Int, newPos: Int) =
                    oldItems[oldPos] == newItems[newPos]
            })
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int =
            when (items[position]) {
                is TileItem.Link -> VIEW_TYPE_LINK
                TileItem.AddShortcut -> VIEW_TYPE_ADD
            }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == VIEW_TYPE_ADD) {
                AddHolder(ViewHomeTileAddBinding.inflate(inflater, parent, false))
            } else {
                LinkHolder(ViewHomeTileBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = items[position]
            if (holder is LinkHolder && item is TileItem.Link) {
                holder.bind(item.link, item.index, mode == Config.HomePageLinksMode.BOOKMARKS)
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is LinkHolder) holder.recycle()
            super.onViewRecycled(holder)
        }
    }

    private inner class AddHolder(vb: ViewHomeTileAddBinding) : RecyclerView.ViewHolder(vb.root) {
        init {
            vb.llAddTile.layoutParams = vb.llAddTile.layoutParams.apply {
                height = resources.getDimensionPixelSize(
                    if (compact) R.dimen.ds_home_tile_height_compact else R.dimen.ds_home_tile_height
                )
            }
            vb.llAddTile.setOnClickListener { openAddBookmarkDialog() }
        }
    }

    private inner class LinkHolder(val vb: ViewHomeTileBinding) : RecyclerView.ViewHolder(vb.root) {
        private var boundItem: HomePageLink? = null
        private var boundIndex: Int = -1
        private var faviconJob: Job? = null
        private val placeholderTint = ColorStateList.valueOf(context.themeColor(R.attr.tbColorDsIcon))

        init {
            vb.llTile.layoutParams = vb.llTile.layoutParams.apply {
                height = resources.getDimensionPixelSize(
                    if (compact) R.dimen.ds_home_tile_height_compact else R.dimen.ds_home_tile_height
                )
            }
            vb.ivIcon.outlineProvider = iconOutlineProvider
            vb.ivIcon.clipToOutline = true
            vb.llTile.setOnClickListener { boundItem?.let { callback?.openUrl(it.url) } }
            vb.llTile.setOnLongClickListener {
                val item = boundItem ?: return@setOnLongClickListener false
                showTileOptions(item, boundIndex)
                true
            }
            vb.llTile.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
                    val item = boundItem ?: return@setOnKeyListener false
                    showTileOptions(item, boundIndex)
                    true
                } else false
            }
            vb.ibMore.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                showTileOptions(item, boundIndex)
            }
        }

        fun bind(link: HomePageLink, index: Int, showEditButton: Boolean) {
            boundItem = link
            boundIndex = index
            val rawHost = Uri.parse(link.url).host
            val host = rawHost?.ifEmpty { null } ?: link.url
            val title = link.title.ifBlank { host }.ifBlank { link.url }
            vb.tvTitle.text = title
            vb.tvSubtitle.text = link.description?.takeIf { it.isNotBlank() } ?: host.ifBlank { link.url }
            vb.ibMore.isVisible = showEditButton
            vb.ibMore.contentDescription = context.getString(R.string.options_of, title)
            loadFavicon(link, rawHost, showEditButton)
        }

        private fun loadFavicon(link: HomePageLink, host: String?, isBookmark: Boolean) {
            faviconJob?.cancel()
            faviconJob = null
            val cached = host?.let { FaviconsPool.cachedBitmap(it) }
            if (cached != null) {
                showBitmap(cached)
                return
            }
            showPlaceholder(if (isBookmark) R.drawable.ic_favorites else R.drawable.ic_history)
            val scope = activity?.lifecycleScope ?: return
            val expectedKey = link.stableKey
            faviconJob = scope.launch {
                val bitmap = FaviconsPool.get(link.url) ?: return@launch
                if (boundItem?.stableKey != expectedKey) return@launch
                showBitmap(bitmap)
            }
        }

        private fun showBitmap(bitmap: android.graphics.Bitmap) {
            ImageViewCompat.setImageTintList(vb.ivIcon, null)
            vb.ivIcon.setPadding(0, 0, 0, 0)
            vb.ivIcon.setImageBitmap(bitmap)
        }

        private fun showPlaceholder(@DrawableRes iconRes: Int) {
            vb.ivIcon.setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
            ImageViewCompat.setImageTintList(vb.ivIcon, placeholderTint)
            vb.ivIcon.setImageResource(iconRes)
        }

        fun recycle() {
            faviconJob?.cancel()
            faviconJob = null
            boundItem = null
            boundIndex = -1
        }
    }

    companion object {
        private const val VIEW_TYPE_LINK = 0
        private const val VIEW_TYPE_ADD = 1
        private const val DEFAULT_TV_SPANS = 4
        private const val MIN_SPANS = 2
        private const val MAX_SPANS = 4

        @DrawableRes
        internal fun engineIconRes(engineName: String): Int = when (engineName) {
            "google" -> R.drawable.engine_google
            "bing" -> R.drawable.engine_bing
            "yahoo" -> R.drawable.engine_yahoo
            "ddg" -> R.drawable.engine_ddg
            "yandex" -> R.drawable.engine_yandex
            "startpage" -> R.drawable.engine_startpage
            else -> R.drawable.engine_custom
        }

        internal fun isValidSearchTemplate(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || !trimmed.contains("[query]") || trimmed.any { it.isWhitespace() }) return false
            val sample = trimmed.replace("[query]", "test")
            val uri = Uri.parse(sample)
            val scheme = uri.scheme?.lowercase() ?: return false
            return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        }
    }
}
