package com.arsenaldo.browser

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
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
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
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

    private val accent = Color.rgb(36, 107, 253)
    private val ink = Color.rgb(60, 64, 70)
    private val softBlue = Color.rgb(220, 233, 255)

    private lateinit var root: FrameLayout
    private lateinit var home: FrameLayout
    private lateinit var browser: LinearLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var addressBar: EditText
    private lateinit var urlText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cursor: View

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

    private fun chip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 16f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(22), 0, dp(22), 0)
        isFocusable = true
        isClickable = true
        background = focusBg(Color.argb(70, 255, 255, 255), Color.WHITE, 22, accent)
        setOnFocusChangeListener { v, f -> (v as TextView).setTextColor(if (f) accent else Color.WHITE) }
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
        home = FrameLayout(this)
        val menuId = View.generateViewId()
        val addrId = View.generateViewId()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), 0, dp(32), 0)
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

        val pillNormal = pill(Color.argb(240, 255, 255, 255), Color.TRANSPARENT)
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
            imeOptions = EditorInfo.IME_ACTION_GO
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

        val pillWidth = minOf(resources.displayMetrics.widthPixels - dp(64), dp(760))
        column.addView(searchWrap, LinearLayout.LayoutParams(pillWidth, dp(64)).apply { topMargin = dp(32) })

        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(
            "YouTube" to "https://www.youtube.com",
            "Google" to "https://www.google.com",
            "Wikipedia" to "https://ru.wikipedia.org",
            "Яндекс" to "https://ya.ru"
        ).forEach { (label, url) ->
            chips.addView(chip(label) { navigate(url) }, LinearLayout.LayoutParams(-2, dp(44)).apply {
                marginStart = dp(6); marginEnd = dp(6)
            })
        }
        column.addView(chips, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(28) })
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

        urlText = TextView(this).apply {
            textSize = 15f
            setTextColor(ink)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
            isFocusable = true
            isClickable = true
            background = focusBg(Color.rgb(240, 243, 248), softBlue, 22, accent)
            setOnClickListener { showUrlDialog() }
        }
        toolbar.addView(urlText, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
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
        urlText.text = pretty(w.url)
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

    private fun showTabs() {
        val titles = tabs.mapIndexed { i, t ->
            (if (i == cur) "● " else "    ") + t.title.ifBlank { "Новая вкладка" }
        }.toMutableList()
        titles.add("＋  Новая вкладка")
        AlertDialog.Builder(this).setTitle("Вкладки (${tabs.size})")
            .setItems(titles.toTypedArray()) { _, i ->
                if (i == tabs.size) newTab() else tabActions(i)
            }.show()
    }

    private fun tabActions(i: Int) {
        AlertDialog.Builder(this).setTitle(tabs[i].title.ifBlank { "Вкладка" })
            .setItems(arrayOf("Перейти", "Закрыть вкладку")) { _, which ->
                if (which == 0) switchTab(i) else closeTab(i)
            }.show()
    }

    private fun showUrlDialog() {
        val input = EditText(this).apply {
            setText(webView.url ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            setPadding(dp(24), dp(12), dp(24), dp(12))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Адрес или поисковый запрос")
            .setView(input)
            .setPositiveButton("Перейти") { _, _ -> navigate(input.text.toString()) }
            .setNegativeButton("Отмена", null)
            .create()
        input.setOnEditorActionListener { _, _, _ ->
            dialog.dismiss()
            navigate(input.text.toString())
            true
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    // ======================= Меню =======================

    private fun showMainMenu() {
        val items = arrayOf("Вкладки (${tabs.size})", "Избранное", "История", "Загрузки", "Настройки")
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> showTabs()
                1 -> showBookmarks()
                2 -> showHistory()
                3 -> showDownloads()
                4 -> showSettings()
            }
        }.show()
    }

    private fun showPageMenu() {
        val siteAllowed = currentHost.isNotEmpty() && allowSites.contains(currentHost)
        val items = arrayOf(
            "На главную",
            "Новая вкладка",
            "Вкладки (${tabs.size})",
            "Добавить в избранное",
            "Избранное",
            "История",
            if (siteAllowed) "Реклама на этом сайте: разрешена" else "Реклама на этом сайте: блокируется",
            "Загрузки",
            "Настройки"
        )
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> showHome()
                1 -> newTab()
                2 -> showTabs()
                3 -> addBookmark()
                4 -> showBookmarks()
                5 -> showHistory()
                6 -> toggleSiteAds()
                7 -> showDownloads()
                8 -> showSettings()
            }
        }.show()
    }

    private fun toggleSiteAds() {
        val host = currentHost
        if (host.isEmpty()) { toast("Сайт не открыт"); return }
        if (allowSites.contains(host)) {
            allowSites.remove(host)
            toast("Реклама на $host блокируется")
        } else {
            allowSites.add(host)
            toast("Реклама на $host разрешена")
        }
        prefs.edit().putStringSet("adAllow", allowSites.toSet()).apply()
        webView.reload()
    }

    private fun addBookmark() {
        val url = webView.url ?: return
        if (isBlankUrl(url)) return
        bookmarks.add(url)
        prefs.edit().putStringSet("bookmarks", bookmarks.toSet()).apply()
        toast("Добавлено в избранное")
    }

    private fun showBookmarks() {
        val values = bookmarks.toTypedArray()
        if (values.isEmpty()) { toast("Избранное пока пусто"); return }
        AlertDialog.Builder(this).setTitle("Избранное")
            .setItems(values) { _, i -> navigate(values[i]) }.show()
    }

    private fun showHistory() {
        val values = history.distinct().takeLast(50).reversed().toTypedArray()
        if (values.isEmpty()) { toast("История пока пуста"); return }
        AlertDialog.Builder(this).setTitle("История")
            .setItems(values) { _, i -> navigate(values[i]) }.show()
    }

    private fun showDownloads() {
        val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val files = dir?.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
        if (files.isEmpty()) { toast("Загрузок пока нет"); return }
        val names = files.map { "${it.name}  (${it.length() / 1024} КБ)" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Загрузки")
            .setItems(names) { _, i -> confirmDelete(files[i]) }.show()
    }

    private fun confirmDelete(file: File) {
        AlertDialog.Builder(this).setTitle("Удалить файл?").setMessage(file.name)
            .setPositiveButton("Удалить") { _, _ ->
                toast(if (file.delete()) "Файл удалён" else "Не удалось удалить")
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun showSettings() {
        val items = arrayOf(
            "Блокировка рекламы: " + (if (adBlockOn) "вкл" else "выкл"),
            "Режим ПК-сайта: " + (if (desktopMode) "вкл" else "выкл"),
            "Очистить историю",
            "Очистить избранное",
            "Очистить cookies и кэш",
            "О браузере"
        )
        AlertDialog.Builder(this).setTitle("Настройки").setItems(items) { _, which ->
            when (which) {
                0 -> {
                    adBlockOn = !adBlockOn
                    prefs.edit().putBoolean("adblock", adBlockOn).apply()
                    toast("Блокировка рекламы: " + (if (adBlockOn) "включена" else "выключена"))
                }
                1 -> {
                    desktopMode = !desktopMode
                    prefs.edit().putBoolean("desktop", desktopMode).apply()
                    tabs.forEach { it.web.settings.userAgentString = if (desktopMode) DESKTOP_UA else null }
                    if (!isBlankUrl(webView.url)) webView.reload()
                    toast("Режим ПК-сайта: " + (if (desktopMode) "включён" else "выключен"))
                }
                2 -> { history.clear(); prefs.edit().remove("history").apply(); toast("История очищена") }
                3 -> { bookmarks.clear(); prefs.edit().remove("bookmarks").apply(); toast("Избранное очищено") }
                4 -> {
                    CookieManager.getInstance().removeAllCookies(null)
                    WebStorage.getInstance().deleteAllData()
                    tabs.forEach { it.web.clearCache(true) }
                    toast("Cookies и кэш очищены")
                }
                5 -> AlertDialog.Builder(this).setTitle("arsenaldo browser")
                    .setMessage("Версия 0.3.0\nУправление пультом: стрелки двигают курсор, OK — клик.")
                    .setPositiveButton("ОК", null).show()
            }
        }.show()
    }

    // ======================= Загрузки =======================

    private fun startDownload(url: String, ua: String?, cd: String?, mime: String?) {
        try {
            val name = URLUtil.guessFileName(url, cd, mime)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                if (!mime.isNullOrBlank()) setMimeType(mime)
                if (!ua.isNullOrBlank()) addRequestHeader("User-Agent", ua)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalFilesDir(this@MainActivity, Environment.DIRECTORY_DOWNLOADS, name)
            }
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("Загрузка начата: $name")
        } catch (e: Exception) {
            toast("Не удалось начать загрузку")
        }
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
            urlText.requestFocus()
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
            urlText.text = pretty(url)
            progress.progress = 0
            progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (view === webView) {
                urlText.text = pretty(url)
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
