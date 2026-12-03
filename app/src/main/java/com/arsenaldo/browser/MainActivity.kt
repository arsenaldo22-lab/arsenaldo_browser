package com.arsenaldo.browser

import android.app.Activity
import android.Manifest
import android.app.Dialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

class MainActivity : Activity() {

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private const val WEB_SLOT = 2          // позиция WebView внутри browser (0 = панель, 1 = прогресс)
        private const val MAX_TABS = 8
        private const val JS_TOGGLE =
            "(function(){var v=document.querySelector('video');if(v){if(v.paused){v.play()}else{v.pause()}}})()"
    }

    private class Tab(val web: WebView, var title: String = "Новая вкладка")

    private class MenuItem(
        val icon: Int,
        val label: String,
        val detail: String? = null,
        val toggle: (() -> Boolean)? = null,
        val on: Boolean = false,
        val action: (() -> Unit)? = null,
        val progress: Int = -1
    )

    private class DlInfo(val id: Long, val name: String, val status: Int, val total: Long, val done: Long, val mime: String?)
    private class PendingDl(val url: String, val ua: String?, val cd: String?, val mime: String?)

    private val accent = Color.rgb(36, 107, 253)
    private val ink = Color.rgb(60, 64, 70)
    private val softBlue = Color.rgb(220, 233, 255)

    private lateinit var root: FrameLayout
    private lateinit var home: FrameLayout
    private lateinit var browser: LinearLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var addressBar: EditText
    private lateinit var urlField: EditText
    private var urlEditing = false
    private lateinit var progress: ProgressBar
    private lateinit var cursor: View
    private lateinit var dlChip: LinearLayout
    private lateinit var dlChipText: TextView
    private lateinit var dlChipBar: ProgressBar
    private var pendingDl: PendingDl? = null
    private var polling = false
    private val lastStatus = mutableMapOf<Long, Int>()
    private val pollRunnable = Runnable { pollDownloads() }
    private val hideChip = Runnable { dlChip.visibility = View.GONE }

    private val tabs = mutableListOf<Tab>()
    private var cur = 0
    private val webView: WebView
        get() = tabs[cur].web

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fsPointer = false

    private var cx = -1f
    private var cy = -1f
    private val handler = Handler(Looper.getMainLooper())
    private val dimCursor = Runnable { cursor.animate().alpha(0.35f).setDuration(300).start() }

    private val bookmarks = linkedSetOf<String>()
    private val history = mutableListOf<String>()
    private val allowSites = CopyOnWriteArraySet<String>()
    @Volatile private var adBlockOn = true
    @Volatile private var currentHost = ""
    private var desktopMode = true

    private val blockedHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "googletagservices.com",
        "adservice.google.com", "2mdn.net", "adnxs.com", "taboola.com", "outbrain.com",
        "amazon-adsystem.com", "criteo.com", "criteo.net", "adsrvr.org", "adform.net",
        "rubiconproject.com", "pubmatic.com", "openx.net", "casalemedia.com", "bidswitch.net",
        "smartadserver.com", "teads.tv", "moatads.com", "scorecardresearch.com", "advertising.com",
        "an.yandex.ru", "yandexadexchange.net", "adfox.ru", "adriver.ru", "ad.mail.ru", "begun.ru"
    )
    private val prefs by lazy { getSharedPreferences("arsenaldo", MODE_PRIVATE) }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bookmarks.addAll(prefs.getStringSet("bookmarks", emptySet()) ?: emptySet())
        allowSites.addAll(prefs.getStringSet("adAllow", emptySet()) ?: emptySet())
        history.addAll(prefs.getString("history", "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList())
        adBlockOn = prefs.getBoolean("adblock", true)
        desktopMode = prefs.getBoolean("desktop", true)
        buildUi()
        showHome()
    }

    override fun onPause() {
        if (tabs.isNotEmpty()) webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (tabs.isNotEmpty()) webView.onResume()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tabs.forEach { it.web.destroy() }
        super.onDestroy()
    }

    // ======================= UI helpers =======================

    private fun focusBg(normal: Int, focused: Int, radiusDp: Int, focusStroke: Int): StateListDrawable {
        fun shape(fill: Int, stroke: Int) = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != Color.TRANSPARENT) setStroke(dp(3), stroke)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(focused, focusStroke))
            addState(intArrayOf(android.R.attr.state_pressed), shape(focused, focusStroke))
            addState(intArrayOf(), shape(normal, Color.TRANSPARENT))
        }
    }

    private fun iconButton(
        res: Int, desc: String, sizeDp: Int, tint: Int,
        normal: Int, focused: Int, stroke: Int, onClick: () -> Unit
    ): ImageView = ImageView(this).apply {
        setImageResource(res)
        setColorFilter(tint)
        contentDescription = desc
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp(sizeDp / 4)
        setPadding(pad, pad, pad, pad)
        isFocusable = true
        isClickable = true
        background = focusBg(normal, focused, sizeDp / 2, stroke)
        setOnClickListener { onClick() }
    }

    private fun pill(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(32).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(dp(3), stroke)
    }

    // ======================= Layout =======================

    @Suppress("DEPRECATION")
    private fun buildUi() {
        root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(61, 155, 245), Color.rgb(143, 208, 255))
            )
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
                insets
            }
        }
        buildHome()
        buildBrowser()

        // Индикатор загрузки
        dlChipText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        dlChipBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(70, 255, 255, 255))
        }
        val chipColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(dlChipText, LinearLayout.LayoutParams(-1, -2))
            addView(dlChipBar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(6) })
        }
        dlChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 32, 36, 44))
                cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            elevation = dp(8).toFloat()
            visibility = View.GONE
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_download)
                setColorFilter(Color.WHITE)
            }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) })
            addView(chipColumn, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(dlChip, FrameLayout.LayoutParams(dp(380), -2, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(24); bottomMargin = dp(24)
        })

        // Виртуальный курсор (поверх всего)
        cursor = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(3), accent)
            }
            elevation = dp(10).toFloat()
            visibility = View.GONE
            isFocusable = false
        }
        root.addView(cursor, FrameLayout.LayoutParams(dp(22), dp(22)))
        setContentView(root)
    }

    private fun buildHome() {
        home = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        val menuId = View.generateViewId()
        val addrId = View.generateViewId()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(32), 0, dp(32), dp(40))
        }

        val title = TextView(this).apply {
            text = "arsenaldo browser"
            textSize = 46f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = -0.02f
            gravity = Gravity.CENTER
            setShadowLayer(dp(8).toFloat(), 0f, dp(2).toFloat(), Color.argb(80, 0, 50, 120))
        }
        column.addView(title, LinearLayout.LayoutParams(-2, -2))

        val pillNormal = pill(Color.WHITE, Color.TRANSPARENT)
        val pillFocused = pill(Color.WHITE, accent)
        val searchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillNormal
            elevation = dp(6).toFloat()
            setPadding(dp(22), 0, dp(10), 0)
        }
        val searchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(Color.rgb(125, 130, 138))
        }
        searchWrap.addView(searchIcon, LinearLayout.LayoutParams(dp(24), dp(24)))

        addressBar = EditText(this).apply {
            id = addrId
            hint = "Поиск Google или адрес сайта"
            textSize = 20f
            setTextColor(Color.rgb(32, 33, 36))
            setHintTextColor(Color.rgb(125, 130, 138))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            background = null
            setPadding(dp(14), 0, dp(8), 0)
            nextFocusUpId = menuId
            setOnEditorActionListener { _, _, _ -> navigate(text.toString()); true }
            setOnFocusChangeListener { _, f -> searchWrap.background = if (f) pillFocused else pillNormal }
        }
        searchWrap.addView(addressBar, LinearLayout.LayoutParams(0, -1, 1f))

        val mic = iconButton(
            R.drawable.ic_mic, "Голосовой поиск", 48, accent,
            Color.TRANSPARENT, softBlue, accent
        ) { startVoiceSearch() }
        mic.nextFocusUpId = menuId
        searchWrap.addView(mic, LinearLayout.LayoutParams(dp(48), dp(48)))

        val pillWidth = minOf(resources.displayMetrics.widthPixels - dp(96), dp(1200))
        column.addView(searchWrap, LinearLayout.LayoutParams(pillWidth, dp(64)).apply { topMargin = dp(32) })

        home.addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        val menu = iconButton(
            R.drawable.ic_more, "Меню", 52, Color.WHITE,
            Color.TRANSPARENT, Color.argb(90, 255, 255, 255), Color.WHITE
        ) { showMainMenu() }
        menu.id = menuId
        menu.nextFocusDownId = addrId
        home.addView(menu, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(20); marginEnd = dp(24)
        })

        root.addView(home, FrameLayout.LayoutParams(-1, -1))
    }

    private fun buildBrowser() {
        browser = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }

        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            elevation = dp(4).toFloat()
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        fun barButton(res: Int, desc: String, onClick: () -> Unit) =
            iconButton(res, desc, 44, ink, Color.TRANSPARENT, softBlue, accent, onClick)

        toolbar.addView(barButton(R.drawable.ic_back, "Назад") { goBackOrHome() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(barButton(R.drawable.ic_reload, "Обновить") { webView.reload() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(barButton(R.drawable.ic_home, "На главную") { showHome() }, LinearLayout.LayoutParams(dp(44), dp(44)))

        urlField = EditText(this).apply {
            hint = "Адрес или поисковый запрос"
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(Color.rgb(125, 130, 138))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            isCursorVisible = false
            background = focusBg(Color.rgb(240, 243, 248), softBlue, 22, accent)
            setOnClickListener { startUrlEdit() }
            setOnEditorActionListener { _, _, _ ->
                val q = text.toString()
                stopUrlEdit()
                navigate(q)
                true
            }
            setOnFocusChangeListener { _, f -> if (!f && urlEditing) stopUrlEdit() }
            setOnKeyListener { v, keyCode, ev ->
                if (!urlEditing && ev.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    v.focusSearch(if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) View.FOCUS_LEFT else View.FOCUS_RIGHT)
                        ?.requestFocus()
                    true
                } else false
            }
        }
        toolbar.addView(urlField, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginStart = dp(8); marginEnd = dp(8)
        })
        toolbar.addView(barButton(R.drawable.ic_more, "Меню страницы") { showPageMenu() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        browser.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            visibility = View.INVISIBLE
        }
        browser.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))

        tabs.add(Tab(newWebView()))
        cur = 0
        browser.addView(webView, WEB_SLOT, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(browser, FrameLayout.LayoutParams(-1, -1))
    }

    private fun newWebView(): WebView = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadsImagesAutomatically = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.userAgentString = if (desktopMode) DESKTOP_UA else null
        webViewClient = BrowserClient()
        webChromeClient = BrowserChrome()
        setBackgroundColor(Color.WHITE)
        isFocusable = true
        isFocusableInTouchMode = true
        setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            startDownload(url, userAgent, contentDisposition, mimeType)
        }
        setOnFocusChangeListener { v, hasFocus ->
            if (v === webView) {
                if (hasFocus) showCursor() else cursor.visibility = View.GONE
            }
        }
    }

    // ======================= Навигация и вкладки =======================

    private fun isBlankUrl(url: String?) = url.isNullOrBlank() || url == "about:blank"

    private fun showHome() {
        home.visibility = View.VISIBLE
        browser.visibility = View.GONE
        cursor.visibility = View.GONE
        addressBar.setText("")
        addressBar.requestFocus()
    }

    private fun navigate(raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) return
        val target = when {
            value.startsWith("http://") || value.startsWith("https://") -> value
            value.contains(".") && !value.contains(" ") -> "https://$value"
            else -> "https://www.google.com/search?q=" + Uri.encode(value)
        }
        home.visibility = View.GONE
        browser.visibility = View.VISIBLE
        webView.loadUrl(target)
        webView.requestFocus()
    }

    private fun goBackOrHome() {
        if (webView.canGoBack()) webView.goBack() else showHome()
    }

    private fun browserVisible() = browser.visibility == View.VISIBLE

    private fun attachCurrent() {
        val w = webView
        (w.parent as? ViewGroup)?.removeView(w)
        browser.addView(w, WEB_SLOT, LinearLayout.LayoutParams(-1, 0, 1f))
        w.onResume()
        updateUrlField(w.url)
        progress.visibility = View.INVISIBLE
        currentHost = hostOf(w.url)
        if (isBlankUrl(w.url)) {
            showHome()
        } else {
            home.visibility = View.GONE
            browser.visibility = View.VISIBLE
            w.requestFocus()
        }
    }

    private fun switchTab(i: Int) {
        if (i !in tabs.indices) return
        browser.removeView(webView)
        cur = i
        attachCurrent()
    }

    private fun newTab() {
        if (tabs.size >= MAX_TABS) { toast("Максимум $MAX_TABS вкладок"); return }
        browser.removeView(webView)
        tabs.add(Tab(newWebView()))
        cur = tabs.size - 1
        attachCurrent()
    }

    private fun closeTab(i: Int) {
        if (i !in tabs.indices) return
        val closingCurrent = i == cur
        val tab = tabs.removeAt(i)
        if (closingCurrent) browser.removeView(tab.web)
        tab.web.destroy()
        if (tabs.isEmpty()) {
            tabs.add(Tab(newWebView()))
            cur = 0
            attachCurrent()
        } else if (closingCurrent) {
            cur = minOf(i, tabs.size - 1)
            attachCurrent()
        } else if (i < cur) {
            cur--
        }
    }

    // ======================= Адресная строка =======================

    private fun imm() = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun updateUrlField(url: String?) {
        if (!urlEditing) urlField.setText(pretty(url))
    }

    private fun startUrlEdit() {
        urlEditing = true
        urlField.isCursorVisible = true
        val u = webView.url
        urlField.setText(if (isBlankUrl(u)) "" else u)
        urlField.selectAll()
        imm().showSoftInput(urlField, 0)
    }

    private fun stopUrlEdit() {
        urlEditing = false
        urlField.isCursorVisible = false
        imm().hideSoftInputFromWindow(urlField.windowToken, 0)
        urlField.setText(pretty(webView.url))
    }

    // ======================= Графические меню =======================

    private fun makeSwitch(on: Boolean): FrameLayout {
        val sw = FrameLayout(this)
        val knob = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            elevation = dp(2).toFloat()
        }
        sw.addView(knob, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER_VERTICAL))
        setSwitch(sw, on)
        return sw
    }

    private fun setSwitch(sw: FrameLayout, on: Boolean) {
        sw.background = GradientDrawable().apply {
            setColor(if (on) accent else Color.rgb(190, 196, 205))
            cornerRadius = dp(14).toFloat()
        }
        val knob = sw.getChildAt(0)
        val lp = knob.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.CENTER_VERTICAL or (if (on) Gravity.END else Gravity.START)
        lp.marginStart = if (on) 0 else dp(3)
        lp.marginEnd = if (on) dp(3) else 0
        knob.layoutParams = lp
    }

    private fun menuRow(dialog: Dialog, item: MenuItem): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            isFocusable = true
            isClickable = true
            background = focusBg(Color.TRANSPARENT, softBlue, 14, accent)
        }
        row.addView(ImageView(this).apply {
            setImageResource(item.icon)
            setColorFilter(ink)
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        val labelView = TextView(this).apply {
            text = item.label
            textSize = 17f
            setTextColor(Color.rgb(32, 33, 36))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        if (item.progress >= 0) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(8), 0)
            }
            col.addView(labelView, LinearLayout.LayoutParams(-1, -2))
            col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                setProgress(item.progress)
                progressTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(225, 230, 238))
            }, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        } else {
            labelView.setPadding(dp(16), 0, dp(8), 0)
            row.addView(labelView, LinearLayout.LayoutParams(0, -2, 1f))
        }

        val tg = item.toggle
        var sw: FrameLayout? = null
        if (tg != null) {
            sw = makeSwitch(item.on)
            row.addView(sw, LinearLayout.LayoutParams(dp(48), dp(28)))
        } else if (item.detail != null) {
            row.addView(TextView(this).apply {
                text = item.detail
                textSize = 14f
                setTextColor(Color.rgb(125, 130, 138))
                maxLines = 1
            }, LinearLayout.LayoutParams(-2, -2))
        }
        row.setOnClickListener {
            if (tg != null) {
                val state = tg()
                sw?.let { setSwitch(it, state) }
            } else {
                dialog.dismiss()
                item.action?.invoke()
            }
        }
        return row
    }

    private fun showPanel(title: String, items: List<MenuItem>, subtitle: String? = null) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(24).toFloat()
            }
            setPadding(dp(12), dp(18), dp(12), dp(12))
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(Color.rgb(32, 33, 36))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), 0, dp(14), dp(if (subtitle == null) 10 else 4))
        }, LinearLayout.LayoutParams(-1, -2))
        if (subtitle != null) {
            card.addView(TextView(this).apply {
                text = subtitle
                textSize = 14f
                setTextColor(Color.rgb(110, 115, 122))
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(14), 0, dp(14), dp(10))
            }, LinearLayout.LayoutParams(-1, -2))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.forEach { item ->
            list.addView(menuRow(dialog, item), LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(2) })
        }
        val scroll = ScrollView(this).apply { addView(list) }
        val chrome = dp(48) + dp(90) + (if (subtitle != null) dp(50) else 0)
        val maxList = resources.displayMetrics.heightPixels - chrome
        card.addView(scroll, LinearLayout.LayoutParams(-1, minOf(items.size * dp(58), maxList)))

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setGravity(Gravity.TOP or Gravity.END)
            val lp = attributes
            lp.x = dp(24)
            lp.y = dp(24)
            lp.dimAmount = 0.45f
            attributes = lp
            setLayout(
                minOf(dp(440), resources.displayMetrics.widthPixels - dp(48)),
                WindowManager.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.show()
    }

    // ======================= Меню =======================

    private fun showMainMenu() {
        showPanel("Меню", listOf(
            MenuItem(R.drawable.ic_tab, "Вкладки", detail = "${tabs.size}", action = { showTabs() }),
            MenuItem(R.drawable.ic_bookmark, "Избранное", action = { showBookmarks() }),
            MenuItem(R.drawable.ic_history, "История", action = { showHistory() }),
            MenuItem(R.drawable.ic_download, "Загрузки", action = { showDownloads() }),
            MenuItem(R.drawable.ic_settings, "Настройки", action = { showSettings() })
        ))
    }

    private fun showPageMenu() {
        val blocked = !(currentHost.isNotEmpty() && allowSites.contains(currentHost))
        showPanel("Страница", listOf(
            MenuItem(R.drawable.ic_home, "На главную", action = { showHome() }),
            MenuItem(R.drawable.ic_plus, "Новая вкладка", action = { newTab() }),
            MenuItem(R.drawable.ic_tab, "Вкладки", detail = "${tabs.size}", action = { showTabs() }),
            MenuItem(R.drawable.ic_star, "Добавить в избранное", action = { addBookmark() }),
            MenuItem(R.drawable.ic_bookmark, "Избранное", action = { showBookmarks() }),
            MenuItem(R.drawable.ic_history, "История", action = { showHistory() }),
            MenuItem(R.drawable.ic_shield, "Блокировать рекламу на сайте", toggle = { toggleSiteAds() }, on = blocked),
            MenuItem(R.drawable.ic_download, "Загрузки", action = { showDownloads() }),
            MenuItem(R.drawable.ic_settings, "Настройки", action = { showSettings() })
        ))
    }

    private fun showTabs() {
        val items = mutableListOf<MenuItem>()
        tabs.forEachIndexed { i, t ->
            items.add(
                MenuItem(
                    R.drawable.ic_tab, t.title.ifBlank { "Новая вкладка" },
                    detail = if (i == cur) "текущая" else null,
                    action = { tabActions(i) }
                )
            )
        }
        items.add(MenuItem(R.drawable.ic_plus, "Новая вкладка", action = { newTab() }))
        showPanel("Вкладки (${tabs.size})", items)
    }

    private fun tabActions(i: Int) {
        if (i !in tabs.indices) return
        showPanel(tabs[i].title.ifBlank { "Вкладка" }, listOf(
            MenuItem(R.drawable.ic_tab, "Перейти", action = { switchTab(i) }),
            MenuItem(R.drawable.ic_close, "Закрыть вкладку", action = { closeTab(i) })
        ))
    }

    /** Возвращает true, если реклама на сайте теперь блокируется. */
    private fun toggleSiteAds(): Boolean {
        val host = currentHost
        if (host.isEmpty()) { toast("Сайт не открыт"); return true }
        val nowBlocked = allowSites.contains(host)
        if (nowBlocked) allowSites.remove(host) else allowSites.add(host)
        prefs.edit().putStringSet("adAllow", allowSites.toSet()).apply()
        webView.reload()
        return nowBlocked
    }

    private fun addBookmark() {
        val url = webView.url ?: return
        if (isBlankUrl(url)) return
        bookmarks.add(url)
        prefs.edit().putStringSet("bookmarks", bookmarks.toSet()).apply()
        toast("Добавлено в избранное")
    }

    private fun showBookmarks() {
        if (bookmarks.isEmpty()) { toast("Избранное пока пусто"); return }
        showPanel("Избранное", bookmarks.toList().map { url ->
            MenuItem(R.drawable.ic_bookmark, pretty(url), action = { navigate(url) })
        })
    }

    private fun showHistory() {
        val values = history.distinct().takeLast(50).reversed()
        if (values.isEmpty()) { toast("История пока пуста"); return }
        showPanel("История", values.map { url ->
            MenuItem(R.drawable.ic_history, pretty(url), action = { navigate(url) })
        })
    }

    private fun showDownloads() {
        val list = queryDownloads()
        if (list.isEmpty()) { toast("Загрузок пока нет"); return }
        val items = list.map { d ->
            MenuItem(
                R.drawable.ic_file, d.name,
                detail = downloadStateText(d),
                progress = if (isActiveDl(d) && d.total > 0) pct(d) else -1,
                action = { downloadActions(d) }
            )
        }
        showPanel("Загрузки", items, subtitle = "Файлы сохраняются в папку Download")
    }

    private fun downloadActions(d: DlInfo) {
        val items = mutableListOf<MenuItem>()
        if (d.status == DownloadManager.STATUS_SUCCESSFUL) {
            items.add(MenuItem(R.drawable.ic_file, "Открыть", action = { openDownload(d) }))
            items.add(MenuItem(R.drawable.ic_trash, "Удалить файл", action = { removeDownload(d, "Файл удалён") }))
        } else if (isActiveDl(d)) {
            items.add(MenuItem(R.drawable.ic_close, "Отменить загрузку", action = { removeDownload(d, "Загрузка отменена") }))
        } else {
            items.add(MenuItem(R.drawable.ic_trash, "Убрать из списка", action = { removeDownload(d, "Убрано") }))
        }
        items.add(MenuItem(R.drawable.ic_back, "Назад", action = { showDownloads() }))
        showPanel(d.name, items, subtitle = downloadStateText(d))
    }

    private fun removeDownload(d: DlInfo, message: String) {
        try { dm().remove(d.id) } catch (_: Exception) {}
        saveIds(loadIds().filter { it != d.id })
        lastStatus.remove(d.id)
        toast(message)
    }

    private fun openDownload(d: DlInfo) {
        val uri = try { dm().getUriForDownloadedFile(d.id) } catch (_: Exception) { null }
        if (uri == null) { toast("Файл не найден"); return }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, d.mime ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: Exception) {
            toast("Нет приложения для открытия. Файл лежит в папке Download")
        }
    }

    private fun showSettings() {
        showPanel("Настройки", listOf(
            MenuItem(R.drawable.ic_shield, "Блокировка рекламы", toggle = {
                adBlockOn = !adBlockOn
                prefs.edit().putBoolean("adblock", adBlockOn).apply()
                adBlockOn
            }, on = adBlockOn),
            MenuItem(R.drawable.ic_desktop, "Режим ПК-сайта", toggle = {
                desktopMode = !desktopMode
                prefs.edit().putBoolean("desktop", desktopMode).apply()
                tabs.forEach { it.web.settings.userAgentString = if (desktopMode) DESKTOP_UA else null }
                if (!isBlankUrl(webView.url)) webView.reload()
                desktopMode
            }, on = desktopMode),
            MenuItem(R.drawable.ic_trash, "Очистить историю", action = {
                history.clear()
                prefs.edit().remove("history").apply()
                toast("История очищена")
            }),
            MenuItem(R.drawable.ic_trash, "Очистить избранное", action = {
                bookmarks.clear()
                prefs.edit().remove("bookmarks").apply()
                toast("Избранное очищено")
            }),
            MenuItem(R.drawable.ic_trash, "Очистить cookies и кэш", action = {
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                tabs.forEach { it.web.clearCache(true) }
                toast("Cookies и кэш очищены")
            }),
            MenuItem(R.drawable.ic_info, "О браузере", action = {
                showPanel(
                    "arsenaldo browser",
                    listOf(MenuItem(R.drawable.ic_close, "Закрыть")),
                    subtitle = "Версия 0.5.1. Стрелки на пульте двигают курсор, OK — клик."
                )
            })
        ))
    }

    // ======================= Загрузки =======================

    private fun dm() = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun loadIds(): List<Long> =
        prefs.getString("dlIds", "")?.split(",")?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    private fun saveIds(ids: List<Long>) {
        prefs.edit().putString("dlIds", ids.takeLast(30).joinToString(",")).apply()
    }

    private fun isActiveDl(d: DlInfo) =
        d.status == DownloadManager.STATUS_PENDING || d.status == DownloadManager.STATUS_RUNNING ||
            d.status == DownloadManager.STATUS_PAUSED

    private fun pct(d: DlInfo): Int = if (d.total > 0) (d.done * 100 / d.total).toInt().coerceIn(0, 100) else 0

    private fun fmtSize(bytes: Long): String =
        if (bytes < 1024 * 1024) "${bytes / 1024} КБ"
        else String.format(Locale.getDefault(), "%.1f МБ", bytes / 1048576.0)

    private fun downloadStateText(d: DlInfo): String = when (d.status) {
        DownloadManager.STATUS_SUCCESSFUL -> "готово · " + fmtSize(d.total)
        DownloadManager.STATUS_FAILED -> "ошибка"
        DownloadManager.STATUS_PAUSED -> "пауза"
        DownloadManager.STATUS_PENDING -> "ожидание"
        else -> if (d.total > 0) "${pct(d)}%" else fmtSize(d.done)
    }

    private fun queryDownloads(): List<DlInfo> {
        val ids = loadIds()
        if (ids.isEmpty()) return emptyList()
        val out = mutableListOf<DlInfo>()
        try {
            dm().query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { c ->
                val iId = c.getColumnIndex(DownloadManager.COLUMN_ID)
                val iTitle = c.getColumnIndex(DownloadManager.COLUMN_TITLE)
                val iStatus = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val iTotal = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val iDone = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val iMime = c.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE)
                while (c.moveToNext()) {
                    out.add(
                        DlInfo(
                            c.getLong(iId), c.getString(iTitle) ?: "файл", c.getInt(iStatus),
                            c.getLong(iTotal), c.getLong(iDone), c.getString(iMime)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out.sortedByDescending { it.id }
    }

    private fun startDownload(url: String, ua: String?, cd: String?, mime: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDl = PendingDl(url, ua, cd, mime)
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 77)
            return
        }
        enqueueDownload(url, ua, cd, mime)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 77) {
            val p = pendingDl
            pendingDl = null
            if (p != null) {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    enqueueDownload(p.url, p.ua, p.cd, p.mime)
                } else {
                    toast("Нет разрешения на сохранение файлов")
                }
            }
        }
    }

    private fun enqueueDownload(url: String, ua: String?, cd: String?, mime: String?) {
        try {
            val name = URLUtil.guessFileName(url, cd, mime)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(name)
                if (!mime.isNullOrBlank()) setMimeType(mime)
                if (!ua.isNullOrBlank()) addRequestHeader("User-Agent", ua)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                webView.url?.let { addRequestHeader("Referer", it) }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setVisibleInDownloadsUi(true)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            }
            val id = dm().enqueue(req)
            saveIds(loadIds() + id)
            lastStatus[id] = DownloadManager.STATUS_PENDING
            toast("Загрузка начата: $name")
            showChip(name, 0, false)
            startPolling()
        } catch (e: Exception) {
            toast("Не удалось начать загрузку")
        }
    }

    private fun showChip(text: String, percent: Int, indeterminate: Boolean) {
        handler.removeCallbacks(hideChip)
        dlChipText.text = text
        dlChipBar.isIndeterminate = indeterminate
        if (!indeterminate) dlChipBar.progress = percent
        dlChip.visibility = View.VISIBLE
    }

    private fun startPolling() {
        if (!polling) {
            polling = true
            handler.post(pollRunnable)
        }
    }

    private fun pollDownloads() {
        val list = queryDownloads()
        for (d in list) {
            val prev = lastStatus[d.id]
            if (prev != null && prev != d.status) {
                if (d.status == DownloadManager.STATUS_SUCCESSFUL) {
                    toast("Файл сохранён в папку Download: ${d.name}")
                    showChip("Готово: ${d.name}", 100, false)
                    handler.postDelayed(hideChip, 6000)
                } else if (d.status == DownloadManager.STATUS_FAILED) {
                    toast("Ошибка загрузки: ${d.name}")
                    showChip("Ошибка загрузки: ${d.name}", 0, false)
                    handler.postDelayed(hideChip, 6000)
                }
            }
            lastStatus[d.id] = d.status
        }
        val active = list.filter { isActiveDl(it) }
        if (active.isEmpty()) {
            polling = false
            return
        }
        val d = active.first()
        val extra = if (active.size > 1) " (+${active.size - 1})" else ""
        if (d.total > 0) {
            showChip("${d.name} · ${pct(d)}%$extra", pct(d), false)
        } else {
            showChip("${d.name} · ${fmtSize(d.done)}$extra", 0, true)
        }
        handler.postDelayed(pollRunnable, 700)
    }

    // ======================= Голосовой поиск =======================

    private fun startVoiceSearch() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Поиск Google")
            }
            startActivityForResult(intent, 44)
        } catch (_: Exception) {
            Toast.makeText(this, "Голосовой ввод недоступен на этом устройстве", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 44 && resultCode == RESULT_OK) {
            val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) navigate(spoken)
        }
    }

    // ======================= Пульт: виртуальный курсор =======================

    private fun winLoc(v: View): IntArray {
        val a = IntArray(2)
        v.getLocationInWindow(a)
        return a
    }

    private fun cursorMode(): Boolean =
        customView != null || (browserVisible() && !toolbar.hasFocus())

    private fun placeCursor() {
        val r = winLoc(root)
        cursor.translationX = cx - r[0] - root.paddingLeft - dp(11)
        cursor.translationY = cy - r[1] - root.paddingTop - dp(11)
    }

    private fun showCursor() {
        val target: View = customView ?: webView
        if (target.width == 0) {
            if (browserVisible() || customView != null) handler.postDelayed({ showCursor() }, 50)
            return
        }
        if (cx < 0f) {
            val t = winLoc(target)
            cx = t[0] + target.width / 2f
            cy = t[1] + target.height / 2f
        }
        placeCursor()
        cursor.visibility = View.VISIBLE
        cursor.animate().cancel()
        cursor.alpha = 1f
        handler.removeCallbacks(dimCursor)
        handler.postDelayed(dimCursor, 3500)
    }

    private fun sendMouse(target: View, action: Int, px: Float, py: Float, scroll: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val c = MotionEvent.PointerCoords().apply {
            x = px
            y = py
            pressure = if (action == MotionEvent.ACTION_HOVER_MOVE) 0f else 1f
            size = 1f
        }
        if (scroll != 0f) c.setAxisValue(MotionEvent.AXIS_VSCROLL, scroll)
        val now = SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(
            now, now, action, 1, props, arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        target.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    private fun moveCursor(sx: Int, sy: Int, repeat: Int) {
        val target: View = customView ?: webView
        val t = winLoc(target)
        val left = t[0].toFloat()
        val top = t[1].toFloat()
        val right = left + target.width - 1
        val bottom = top + target.height - 1
        if (cx < 0f) { cx = (left + right) / 2f; cy = (top + bottom) / 2f }

        // Вверх от верхнего края страницы → на панель инструментов
        if (sy < 0 && customView == null && repeat == 0 && cy - top <= dp(6) && webView.scrollY == 0) {
            cursor.visibility = View.GONE
            urlField.requestFocus()
            return
        }

        val step = dp(10) + minOf(repeat, 25) * dp(2)
        cx = (cx + sx * step).coerceIn(left, right)
        cy = (cy + sy * step).coerceIn(top, bottom)
        placeCursor()
        showCursor()
        sendMouse(target, MotionEvent.ACTION_HOVER_MOVE, cx - left, cy - top, 0f)

        val edge = dp(28)
        if (sy < 0 && cy - top <= edge) sendMouse(target, MotionEvent.ACTION_SCROLL, cx - left, cy - top, 1f)
        if (sy > 0 && bottom - cy <= edge) sendMouse(target, MotionEvent.ACTION_SCROLL, cx - left, cy - top, -1f)
    }

    private fun wheel(amount: Float) {
        val target: View = customView ?: webView
        val t = winLoc(target)
        if (cx < 0f) { cx = t[0] + target.width / 2f; cy = t[1] + target.height / 2f }
        sendMouse(target, MotionEvent.ACTION_SCROLL, cx - t[0], cy - t[1], amount)
    }

    private fun clickAtCursor() {
        val target: View = customView ?: webView
        val t = winLoc(target)
        if (cx < 0f) { cx = t[0] + target.width / 2f; cy = t[1] + target.height / 2f }
        val x = cx - t[0]
        val y = cy - t[1]
        val downTime = SystemClock.uptimeMillis()
        val d = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        target.dispatchTouchEvent(d)
        d.recycle()
        handler.postDelayed({
            val u = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
            target.dispatchTouchEvent(u)
            u.recycle()
        }, 60)
        showCursor()
        cursor.animate().scaleX(0.7f).scaleY(0.7f).setDuration(80)
            .withEndAction { cursor.animate().scaleX(1f).scaleY(1f).setDuration(80).start() }
            .start()
    }

    private fun mediaJs(js: String) {
        webView.evaluateJavascript(js, null)
    }

    private fun seek(seconds: Int) {
        mediaJs("(function(){var v=document.querySelector('video');if(v){v.currentTime+=($seconds);}})()")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (cursorMode() && handleBrowserKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleBrowserKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val simpleFullscreen = customView != null && !fsPointer
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!down) return true
                if (simpleFullscreen) {
                    fsPointer = true
                    showCursor()
                    return true
                }
                moveCursor(0, if (e.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1, e.repeatCount)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!down) return true
                val dir = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                if (simpleFullscreen) seek(dir * 10) else moveCursor(dir, 0, e.repeatCount)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (e.keyCode != KeyEvent.KEYCODE_DPAD_CENTER && !e.isFromSource(InputDevice.SOURCE_DPAD)) return false
                if (down && e.repeatCount == 0) {
                    if (simpleFullscreen) mediaJs(JS_TOGGLE) else clickAtCursor()
                }
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down) wheel(5f)
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down) wheel(-5f)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down) mediaJs(JS_TOGGLE)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> {
                if (down) seek(10)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> {
                if (down) seek(-10)
                return true
            }
        }
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (customView != null) {
                if (fsPointer) { fsPointer = false; cursor.visibility = View.GONE } else hideCustomView()
                return true
            }
            if (browserVisible()) { goBackOrHome(); return true }
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (browserVisible()) showPageMenu() else showMainMenu()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        when {
            customView != null -> {
                if (fsPointer) { fsPointer = false; cursor.visibility = View.GONE } else hideCustomView()
            }
            browserVisible() -> goBackOrHome()
            else -> super.onBackPressed()
        }
    }

    private fun hideCustomView() {
        customView?.let { root.removeView(it) }
        customView = null
        fsPointer = false
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        browser.visibility = View.VISIBLE
        cursor.visibility = View.GONE
        webView.requestFocus()
    }

    // ======================= WebView =======================

    private fun pretty(url: String?): String =
        (url ?: "").removePrefix("https://").removePrefix("http://").removePrefix("www.").let {
            if (it == "about:blank") "" else it
        }

    private fun hostOf(url: String?): String =
        Uri.parse(url ?: "").host?.removePrefix("www.")?.lowercase(Locale.ROOT) ?: ""

    private inner class BrowserClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val url = request?.url?.toString() ?: return false
            if (url.startsWith("intent:")) {
                try { startActivity(Intent.parseUri(url, Intent.URI_INTENT_SCHEME)) } catch (_: Exception) {}
                return true
            }
            return false
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            if (!adBlockOn) return super.shouldInterceptRequest(view, request)
            val host = request?.url?.host?.lowercase(Locale.ROOT) ?: return null
            val page = currentHost
            if (page.isNotEmpty() && allowSites.contains(page)) return super.shouldInterceptRequest(view, request)
            if (blockedHosts.any { host == it || host.endsWith(".$it") }) {
                return WebResourceResponse(
                    "text/plain", "utf-8", 204, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0))
                )
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (view !== webView) return
            currentHost = hostOf(url)
            updateUrlField(url)
            progress.progress = 0
            progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (view === webView) {
                updateUrlField(url)
                progress.visibility = View.INVISIBLE
            }
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                history.add(url)
                prefs.edit().putString("history", history.takeLast(200).joinToString("\n")).apply()
            }
        }
    }

    private inner class BrowserChrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (view !== webView) return
            progress.progress = newProgress
            progress.visibility = if (newProgress >= 100) View.INVISIBLE else View.VISIBLE
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            tabs.firstOrNull { it.web === view }?.title = title ?: ""
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) return
            customView = view
            customViewCallback = callback
            fsPointer = false
            browser.visibility = View.GONE
            cursor.visibility = View.GONE
            root.addView(view, root.childCount - 1, FrameLayout.LayoutParams(-1, -1))
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }

        override fun onHideCustomView() { hideCustomView() }

        override fun onPermissionRequest(request: PermissionRequest?) {
            request?.deny()
        }
    }
}
