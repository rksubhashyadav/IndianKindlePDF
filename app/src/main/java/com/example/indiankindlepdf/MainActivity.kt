package com.example.indiankindlepdf

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("indian_kindle_prefs", Context.MODE_PRIVATE) }
    private val renderMutex = Mutex()

    // Root containers (Library vs Reader)
    private lateinit var rootContainer: FrameLayout
    private lateinit var libraryLayout: LinearLayout
    private lateinit var readerLayout: FrameLayout

    // Library UI
    private lateinit var recentListView: ListView
    private val recentBooks = mutableListOf<RecentBook>()

    // Reader UI
    private lateinit var viewPager: ViewPager2
    private lateinit var topToolbar: LinearLayout
    private lateinit var bottomControls: LinearLayout
    private lateinit var tvBookTitle: TextView
    private lateinit var btnBookmarkToggle: Button
    private lateinit var btnContents: Button
    private lateinit var tvPageIndicator: TextView
    private lateinit var readingProgress: ProgressBar
    private lateinit var seekPage: SeekBar
    private lateinit var btnCrop: Button
    private lateinit var loadingSpinner: ProgressBar

    // PDF state
    private var pdfDocument: PDDocument? = null
    private var pdfRenderer: PDFRenderer? = null
    private var currentUriString: String = ""
    private var totalPages: Int = 0
    private var themeMode: Int = 0 // 0 = White, 1 = Sepia, 2 = Night
    private var cropMargins: Boolean = false
    private var controlsVisible: Boolean = false

    // Bookmarks & Table of Contents state
    private val currentBookBookmarks = mutableSetOf<Int>()
    private val tocEntries = mutableListOf<TocEntry>()

    data class RecentBook(val uri: String, val title: String, val lastPage: Int)
    data class TocEntry(val title: String, val pageIndex: Int, val level: Int)

    // System file picker for PDFs
    private val openPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
                // Kuch file managers persistable permission nahi dete, phir bhi open hoga
            }
            val title = getFileName(uri)
            saveRecentBook(uri.toString(), title)
            openBookInReader(uri.toString(), title)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        PDFBoxResourceLoader.init(applicationContext)

        themeMode = prefs.getInt("theme_mode", 0)
        cropMargins = prefs.getBoolean("crop_margins", false)

        buildUi()
        setContentView(rootContainer)
        refreshRecentBooks()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (readerLayout.visibility == View.VISIBLE) {
                    closeBookToLibrary()
                } else {
                    finish()
                }
            }
        })
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun roundedBg(colorHex: String, radiusDp: Int = 10): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun buildUi() {
        rootContainer = FrameLayout(this)

        // ================= 1. LIBRARY SCREEN =================
        libraryLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FAF8F5"))
            setPadding(dp(20), dp(28), dp(20), dp(16))
        }

        val headerTitle = TextView(this).apply {
            text = "IndianKindlePDF"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1C1B1A"))
        }
        libraryLayout.addView(headerTitle)

        val btnOpenPdf = Button(this).apply {
            text = "+ Open PDF from Phone"
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#2B2B2B", 12)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(52)
            ).apply { topMargin = dp(16) }
            setOnClickListener {
                openPdfLauncher.launch(arrayOf("application/pdf"))
            }
        }
        libraryLayout.addView(btnOpenPdf)

        val recentHeader = TextView(this).apply {
            text = "RECENTLY OPENED BOOKS"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#6E6A63"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(24)
                bottomMargin = dp(8)
            }
        }
        libraryLayout.addView(recentHeader)

        recentListView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setOnItemClickListener { _, _, position, _ ->
                val book = recentBooks[position]
                saveRecentBook(book.uri, book.title)
                openBookInReader(book.uri, book.title)
            }
        }
        libraryLayout.addView(recentListView)

        // ================= 2. READER SCREEN =================
        readerLayout = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.WHITE)
        }

        viewPager = ViewPager2(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPageTransformer { page, position ->
                when {
                    position < -1f -> page.alpha = 0f
                    position <= 0f -> {
                        page.alpha = 1f
                        page.translationX = 0f
                        page.scaleX = 1f
                        page.scaleY = 1f
                    }
                    position <= 1f -> {
                        page.alpha = 1f - position * 0.25f
                        page.translationX = page.width * -position * 0.22f
                        val scale = 1f - 0.04f * abs(position)
                        page.scaleX = scale
                        page.scaleY = scale
                    }
                    else -> page.alpha = 0f
                }
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updatePageProgress(position)
                    updateBookmarkButtonState(position)
                    if (currentUriString.isNotEmpty()) {
                        prefs.edit().putInt("last_page_$currentUriString", position).apply()
                    }
                }
            })
        }
        readerLayout.addView(viewPager)

        // Minimal Kindle footer ("Page X of Y" + thin progress bar)
        val footerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        tvPageIndicator = TextView(this).apply {
            text = "Page 1 of 1"
            textSize = 11f
            setTextColor(Color.parseColor("#666666"))
            gravity = Gravity.END
        }
        footerBox.addView(tvPageIndicator)

        readingProgress = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(3)
            ).apply { topMargin = dp(3) }
        }
        footerBox.addView(readingProgress)
        readerLayout.addView(footerBox)

        // Collapsible Top Toolbar (Library + Title + Contents + Bookmark)
        topToolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#EE1E1E1E"))
            setPadding(dp(10), dp(14), dp(10), dp(12))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val btnBack = Button(this).apply {
            text = "← Library"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#3A3A3A", 8)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { closeBookToLibrary() }
        }
        topToolbar.addView(btnBack)

        tvBookTitle = TextView(this).apply {
            text = "Book"
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply {
                    marginStart = dp(8)
                    marginEnd = dp(6)
                }
        }
        topToolbar.addView(tvBookTitle)

        // Contents & Bookmarks list button
        btnContents = Button(this).apply {
            text = "Contents"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#3A3A3A", 8)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { showContentsAndBookmarksDialog() }
        }
        topToolbar.addView(btnContents)

        // Bookmark add/remove toggle button
        btnBookmarkToggle = Button(this).apply {
            text = "☆"
            textSize = 16f
            setTextColor(Color.parseColor("#FFD54F"))
            background = roundedBg("#3A3A3A", 8)
            setPadding(dp(10), dp(2), dp(10), dp(2))
            setOnClickListener { toggleCurrentPageBookmark() }
        }
        topToolbar.addView(btnBookmarkToggle)
        readerLayout.addView(topToolbar)

        // Collapsible Bottom Controls (Page slider, Themes, Brightness, Crop)
        bottomControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE1E1E1E"))
            setPadding(dp(14), dp(12), dp(14), dp(16))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        seekPage = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && totalPages > 0) {
                        viewPager.setCurrentItem(progress, false)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        bottomControls.addView(seekPage)

        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        fun makeThemeBtn(label: String, bgHex: String, textHex: String, mode: Int): Button {
            return Button(this).apply {
                text = label
                textSize = 12f
                isAllCaps = false
                setTextColor(Color.parseColor(textHex))
                background = roundedBg(bgHex, 8)
                layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    marginEnd = if (mode < 2) dp(6) else 0
                }
                setOnClickListener {
                    themeMode = mode
                    prefs.edit().putInt("theme_mode", mode).apply()
                    applyThemeColors()
                    viewPager.adapter?.notifyDataSetChanged()
                }
            }
        }

        themeRow.addView(makeThemeBtn("White", "#FFFFFF", "#111111", 0))
        themeRow.addView(makeThemeBtn("Sepia", "#F4ECD8", "#3B2E1E", 1))
        themeRow.addView(makeThemeBtn("Night", "#141414", "#E0E0E0", 2))
        bottomControls.addView(themeRow)

        val extraRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        val brightLabel = TextView(this).apply {
            text = "Brightness"
            textSize = 12f
            setTextColor(Color.WHITE)
        }
        extraRow.addView(brightLabel)

        val seekBrightness = SeekBar(this).apply {
            max = 100
            progress = 50
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val lp = window.attributes
                        lp.screenBrightness = (progress.coerceAtLeast(5)) / 100f
                        window.attributes = lp
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        extraRow.addView(seekBrightness)

        btnCrop = Button(this).apply {
            text = if (cropMargins) "Crop: ON" else "Crop: OFF"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#3A3A3A", 8)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                cropMargins = !cropMargins
                text = if (cropMargins) "Crop: ON" else "Crop: OFF"
                prefs.edit().putBoolean("crop_margins", cropMargins).apply()
                viewPager.adapter?.notifyDataSetChanged()
            }
        }
        extraRow.addView(btnCrop)
        bottomControls.addView(extraRow)
        readerLayout.addView(bottomControls)

        loadingSpinner = ProgressBar(this).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        readerLayout.addView(loadingSpinner)

        rootContainer.addView(libraryLayout)
        rootContainer.addView(readerLayout)
    }

    // ================= BOOKMARKS & TABLE OF CONTENTS LOGIC =================

    private fun loadBookmarksForBook(uriString: String) {
        currentBookBookmarks.clear()
        val raw = prefs.getString("bookmarks_$uriString", "[]") ?: "[]"
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            currentBookBookmarks.add(arr.getInt(i))
        }
    }

    private fun saveBookmarksForBook() {
        val arr = JSONArray()
        currentBookBookmarks.sorted().forEach { arr.put(it) }
        prefs.edit().putString("bookmarks_$currentUriString", arr.toString()).apply()
    }

    private fun updateBookmarkButtonState(pageIndex: Int) {
        val isSaved = currentBookBookmarks.contains(pageIndex)
        btnBookmarkToggle.text = if (isSaved) "★" else "☆"
    }

    private fun toggleCurrentPageBookmark() {
        if (totalPages <= 0) return
        val page = viewPager.currentItem
        if (currentBookBookmarks.contains(page)) {
            currentBookBookmarks.remove(page)
            Toast.makeText(this, "Bookmark removed (Page ${page + 1})", Toast.LENGTH_SHORT).show()
        } else {
            currentBookBookmarks.add(page)
            Toast.makeText(this, "Bookmarked Page ${page + 1}", Toast.LENGTH_SHORT).show()
        }
        saveBookmarksForBook()
        updateBookmarkButtonState(page)
    }

    private fun extractTableOfContents(doc: PDDocument): List<TocEntry> {
        val list = mutableListOf<TocEntry>()
        val outline = doc.documentCatalog?.documentOutline ?: return list

        fun walkOutline(item: PDOutlineItem?, level: Int) {
            var current = item
            while (current != null) {
                val title = current.title?.trim()
                if (!title.isNullOrEmpty()) {
                    val destPage = try {
                        current.findDestinationPage(doc)
                    } catch (_: Exception) {
                        null
                    }
                    val pageIdx = if (destPage != null) doc.pages.indexOf(destPage) else -1
                    if (pageIdx >= 0) {
                        list.add(TocEntry(title, pageIdx, level))
                    }
                }
                if (current.hasChildren()) {
                    walkOutline(current.firstChild, level + 1)
                }
                current = current.nextSibling
            }
        }

        walkOutline(outline.firstChild, 0)
        return list
    }

    private fun showContentsAndBookmarksDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }

        // Top Tab Switcher: Bookmarks vs Table of Contents
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val btnTabBookmarks = Button(this).apply {
            text = "Bookmarks (${currentBookBookmarks.size})"
            textSize = 13f
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) }
        }

        val btnTabToc = Button(this).apply {
            text = "Contents (${tocEntries.size})"
            textSize = 13f
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
        }

        tabRow.addView(btnTabBookmarks)
        tabRow.addView(btnTabToc)
        container.addView(tabRow)

        val emptyHint = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#666666"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(24), dp(12), dp(24))
            visibility = View.GONE
        }
        container.addView(emptyHint)

        val listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(320)
            )
        }
        container.addView(listView)

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .setNegativeButton("Close", null)
            .create()

        var showingBookmarks = true

        fun renderTab() {
            if (showingBookmarks) {
                btnTabBookmarks.background = roundedBg("#2B2B2B", 8)
                btnTabBookmarks.setTextColor(Color.WHITE)
                btnTabToc.background = roundedBg("#E5E2DC", 8)
                btnTabToc.setTextColor(Color.parseColor("#222222"))

                val sortedPages = currentBookBookmarks.sorted()
                if (sortedPages.isEmpty()) {
                    listView.visibility = View.GONE
                    emptyHint.visibility = View.VISIBLE
                    emptyHint.text = "No bookmarks yet.\nTap ☆ in the top bar to bookmark a page."
                } else {
                    emptyHint.visibility = View.GONE
                    listView.visibility = View.VISIBLE
                    val labels = sortedPages.map { "★  Page ${it + 1} of $totalPages" }
                    listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)

                    listView.setOnItemClickListener { _, _, pos, _ ->
                        val targetPage = sortedPages[pos]
                        viewPager.setCurrentItem(targetPage, false)
                        dialog.dismiss()
                    }
                    listView.setOnItemLongClickListener { _, _, pos, _ ->
                        val targetPage = sortedPages[pos]
                        currentBookBookmarks.remove(targetPage)
                        saveBookmarksForBook()
                        updateBookmarkButtonState(viewPager.currentItem)
                        btnTabBookmarks.text = "Bookmarks (${currentBookBookmarks.size})"
                        Toast.makeText(this, "Deleted bookmark on Page ${targetPage + 1}", Toast.LENGTH_SHORT).show()
                        renderTab()
                        true
                    }
                }
            } else {
                btnTabToc.background = roundedBg("#2B2B2B", 8)
                btnTabToc.setTextColor(Color.WHITE)
                btnTabBookmarks.background = roundedBg("#E5E2DC", 8)
                btnTabBookmarks.setTextColor(Color.parseColor("#222222"))

                if (tocEntries.isEmpty()) {
                    listView.visibility = View.GONE
                    emptyHint.visibility = View.VISIBLE
                    emptyHint.text = "This PDF does not contain a Table of Contents."
                } else {
                    emptyHint.visibility = View.GONE
                    listView.visibility = View.VISIBLE
                    val labels = tocEntries.map { entry ->
                        val indent = "    ".repeat(entry.level.coerceAtMost(3))
                        "$indent${entry.title}  (p. ${entry.pageIndex + 1})"
                    }
                    listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
                    listView.setOnItemClickListener { _, _, pos, _ ->
                        viewPager.setCurrentItem(tocEntries[pos].pageIndex, false)
                        dialog.dismiss()
                    }
                    listView.setOnItemLongClickListener(null)
                }
            }
        }

        btnTabBookmarks.setOnClickListener {
            showingBookmarks = true
            renderTab()
        }
        btnTabToc.setOnClickListener {
            showingBookmarks = false
            renderTab()
        }

        renderTab()
        dialog.show()
    }

    // ================= READER & RENDERING =================

    private fun setImmersiveMode(enable: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enable) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun applyThemeColors() {
        when (themeMode) {
            0 -> {
                readerLayout.setBackgroundColor(Color.WHITE)
                tvPageIndicator.setTextColor(Color.parseColor("#666666"))
            }
            1 -> {
                readerLayout.setBackgroundColor(Color.parseColor("#F4ECD8"))
                tvPageIndicator.setTextColor(Color.parseColor("#5B4636"))
            }
            2 -> {
                readerLayout.setBackgroundColor(Color.parseColor("#121212"))
                tvPageIndicator.setTextColor(Color.parseColor("#888888"))
            }
        }
    }

    private fun openBookInReader(uriString: String, title: String) {
        currentUriString = uriString
        tvBookTitle.text = title
        controlsVisible = false
        topToolbar.visibility = View.GONE
        bottomControls.visibility = View.GONE

        loadBookmarksForBook(uriString)
        tocEntries.clear()

        libraryLayout.visibility = View.GONE
        readerLayout.visibility = View.VISIBLE
        loadingSpinner.visibility = View.VISIBLE
        applyThemeColors()
        setImmersiveMode(true)

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                pdfDocument?.close()
                val uri = Uri.parse(uriString)
                val stream = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("File access denied")
                val doc = PDDocument.load(stream)
                pdfDocument = doc
                pdfRenderer = PDFRenderer(doc)
                totalPages = doc.numberOfPages

                val extractedToc = extractTableOfContents(doc)
                tocEntries.addAll(extractedToc)

                val savedPage = prefs.getInt("last_page_$uriString", 0)
                    .coerceIn(0, (totalPages - 1).coerceAtLeast(0))

                withContext(Dispatchers.Main) {
                    loadingSpinner.visibility = View.GONE
                    seekPage.max = (totalPages - 1).coerceAtLeast(0)
                    readingProgress.max = totalPages.coerceAtLeast(1)
                    viewPager.adapter = PdfPageAdapter()
                    viewPager.setCurrentItem(savedPage, false)
                    updatePageProgress(savedPage)
                    updateBookmarkButtonState(savedPage)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loadingSpinner.visibility = View.GONE
                    Toast.makeText(
                        this@MainActivity,
                        "PDF nahi khul paya: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                    closeBookToLibrary()
                }
            }
        }
    }

    private fun closeBookToLibrary() {
        try {
            pdfDocument?.close()
        } catch (_: Exception) {
        }
        pdfDocument = null
        pdfRenderer = null
        viewPager.adapter = null
        tocEntries.clear()

        readerLayout.visibility = View.GONE
        libraryLayout.visibility = View.VISIBLE
        setImmersiveMode(false)
        refreshRecentBooks()
    }

    private fun updatePageProgress(position: Int) {
        tvPageIndicator.text = "Page ${position + 1} of $totalPages"
        readingProgress.progress = position + 1
        seekPage.progress = position
    }

    private fun toggleControls() {
        controlsVisible = !controlsVisible
        val vis = if (controlsVisible) View.VISIBLE else View.GONE
        topToolbar.visibility = vis
        bottomControls.visibility = vis
    }

    inner class PdfPageAdapter : RecyclerView.Adapter<PdfPageAdapter.PageHolder>() {

        inner class PageHolder(val imageView: ImageView) : RecyclerView.ViewHolder(imageView)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val iv = ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
            }

            val gestureDetector = GestureDetector(
                parent.context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        val w = iv.width.toFloat()
                        val cur = viewPager.currentItem
                        when {
                            e.x < w * 0.25f -> if (cur > 0) viewPager.setCurrentItem(cur - 1, true)
                            e.x > w * 0.75f -> if (cur < totalPages - 1) viewPager.setCurrentItem(cur + 1, true)
                            else -> toggleControls()
                        }
                        return true
                    }
                }
            )

            iv.setOnTouchListener { _, event ->
                gestureDetector.onTouchEvent(event)
                true
            }
            return PageHolder(iv)
        }

        override fun getItemCount(): Int = totalPages

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.imageView.setImageBitmap(null)
            lifecycleScope.launch(Dispatchers.IO) {
                val bmp = renderPage(position)
                withContext(Dispatchers.Main) {
                    if (holder.bindingAdapterPosition == position && bmp != null) {
                        holder.imageView.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private suspend fun renderPage(pageIndex: Int): Bitmap? = renderMutex.withLock {
        val renderer = pdfRenderer ?: return null
        return try {
            var bmp = renderer.renderImage(pageIndex, 1.6f)
            if (cropMargins) {
                bmp = trimMargins(bmp)
            }
            applyThemeFilter(bmp)
        } catch (_: Exception) {
            null
        }
    }

    private fun trimMargins(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        var left = w
        var top = h
        var right = 0
        var bottom = 0

        for (y in 0 until h step 4) {
            for (x in 0 until w step 4) {
                val c = pixels[y * w + x]
                if (Color.red(c) < 245 || Color.green(c) < 245 || Color.blue(c) < 245) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        if (right <= left || bottom <= top) return src
        val pad = 16
        val rect = Rect(
            (left - pad).coerceAtLeast(0),
            (top - pad).coerceAtLeast(0),
            (right + pad).coerceAtMost(w),
            (bottom + pad).coerceAtMost(h)
        )
        return Bitmap.createBitmap(src, rect.left, rect.top, rect.width(), rect.height())
    }

    private fun applyThemeFilter(src: Bitmap): Bitmap {
        if (themeMode == 0) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint()

        val matrix = if (themeMode == 1) {
            ColorMatrix(
                floatArrayOf(
                    0.96f, 0f, 0f, 0f, 0f,
                    0f, 0.91f, 0f, 0f, 0f,
                    0f, 0f, 0.80f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        } else {
            ColorMatrix(
                floatArrayOf(
                    -0.88f, 0f, 0f, 0f, 235f,
                    0f, -0.88f, 0f, 0f, 235f,
                    0f, 0f, -0.88f, 0f, 235f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun getFileName(uri: Uri): String {
        var result = "Book.pdf"
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                result = cursor.getString(idx) ?: result
            }
        }
        return result
    }

    private fun saveRecentBook(uri: String, title: String) {
        val raw = prefs.getString("recent_books", "[]") ?: "[]"
        val oldArr = JSONArray(raw)
        val newArr = JSONArray()

        newArr.put(JSONObject().apply {
            put("uri", uri)
            put("title", title)
        })

        for (i in 0 until oldArr.length()) {
            val obj = oldArr.getJSONObject(i)
            if (obj.getString("uri") != uri && newArr.length() < 15) {
                newArr.put(obj)
            }
        }
        prefs.edit().putString("recent_books", newArr.toString()).apply()
    }

    private fun refreshRecentBooks() {
        val raw = prefs.getString("recent_books", "[]") ?: "[]"
        val arr = JSONArray(raw)
        recentBooks.clear()
        val labels = mutableListOf<String>()

        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val uri = obj.getString("uri")
            val title = obj.getString("title")
            val lastPage = prefs.getInt("last_page_$uri", 0)
            recentBooks.add(RecentBook(uri, title, lastPage))
            labels.add("$title  (Page ${lastPage + 1})")
        }

        recentListView.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            labels
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            pdfDocument?.close()
        } catch (_: Exception) {
        }
    }
}
