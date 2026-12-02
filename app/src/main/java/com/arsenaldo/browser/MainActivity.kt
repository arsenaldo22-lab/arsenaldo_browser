package com.arsenaldo.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.*
import android.text.InputType
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import java.net.URL
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var home: LinearLayout
    private lateinit var addressBar: EditText
    private lateinit var browserTop: LinearLayout
    private lateinit var overflow: TextView
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private val bookmarks = linkedSetOf<String>()
    private val history = mutableListOf<String>()
    private val blockedHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "adnxs.com", "taboola.com", "outbrain.com"
    )
    private val prefs by lazy { getSharedPreferences("arsenaldo", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        bookmarks.addAll(prefs.getStringSet("bookmarks", emptySet()) ?: emptySet())
        history.addAll(prefs.getString("history", "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList())
        buildUi()
        showHome()
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(246, 247, 249)) }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.userAgentString = settings.userAgentString
            webViewClient = BrowserClient()
            webChromeClient = BrowserChrome()
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
            isFocusable = true
            isFocusableInTouchMode = true
        }
        root.addView(webView, FrameLayout.LayoutParams(-1, -1).apply { topMargin = 58 })
        buildBrowserBar()
        buildHome()
        setContentView(root)
    }

    private fun buildHome() {
        home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(56, 20, 56, 20)
            setBackgroundColor(Color.rgb(246, 247, 249))
            isFocusable = true
        }
        val brand = TextView(this).apply {
            text = "arsenaldo"
            textSize = 42f
            setTextColor(Color.rgb(32, 33, 36))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = -0.02f
        }
        val spacer = View(this)
        val searchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.WHITE, 28f, Color.rgb(218, 222, 228), 2)
            setPadding(24, 8, 24, 8)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        addressBar = EditText(this).apply {
            hint = "Поиск Google или адрес сайта"
            textSize = 21f
            setTextColor(Color.rgb(32, 33, 36))
            setHintTextColor(Color.rgb(120, 124, 130))
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            background = null
            isFocusable = true
            isFocusableInTouchMode = true
            setOnEditorActionListener { _, _, _ ->
                navigate(addressBar.text.toString()); true
            }
        }
        searchWrap.addView(addressBar, LinearLayout.LayoutParams(0, 64, 1f))
        val mic = TextView(this).apply {
            text = "🎙"
            textSize = 25f
            gravity = Gravity.CENTER
            contentDescription = "Голосовой поиск"
            isFocusable = true
            setPadding(14, 8, 14, 8)
            setOnClickListener { startVoiceSearch() }
        }
        searchWrap.addView(mic)
        val menu = TextView(this).apply {
            text = "⋮"
            textSize = 34f
            setTextColor(Color.rgb(80, 84, 90))
            gravity = Gravity.CENTER
            isFocusable = true
            setPadding(20, 4, 20, 12)
            contentDescription = "Меню"
            setOnClickListener { showMainMenu() }
        }
        val menuRow = FrameLayout(this).apply {
            addView(menu, FrameLayout.LayoutParams(64, 64, Gravity.RIGHT or Gravity.TOP))
        }
        home.addView(menuRow, LinearLayout.LayoutParams(-1, 64))
        home.addView(brand, LinearLayout.LayoutParams(-1, 78))
        home.addView(View(this), LinearLayout.LayoutParams(1, 28))
        home.addView(searchWrap, LinearLayout.LayoutParams(-1, 84))
        root.addView(home, FrameLayout.LayoutParams(-1, -1))
        searchWrap.setOnClickListener {
            addressBar.requestFocus()
            addressBar.post { addressBar.showSoftInputOnFocus = true }
        }
    }

    private fun buildBrowserBar() {
        browserTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 4, 12, 4)
            background = rounded(Color.WHITE, 22f, Color.rgb(225, 228, 233), 1)
            elevation = 8f
            visibility = View.GONE
        }
        fun action(label: String, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = label; textSize = 22f; gravity = Gravity.CENTER
                setTextColor(Color.DKGRAY); setPadding(12, 8, 12, 8)
                isFocusable = true; setOnClickListener { onClick() }
            }
        browserTop.addView(action("‹") { if (webView.canGoBack()) webView.goBack() else showHome() })
        browserTop.addView(action("↻") { webView.reload() })
        val url = TextView(this).apply {
            text = "Адрес сайта"; textSize = 14f; setTextColor(Color.DKGRAY)
            gravity = Gravity.CENTER_VERTICAL; maxLines = 1
        }
        browserTop.addView(url, LinearLayout.LayoutParams(0, 48, 1f))
        browserTop.addView(action("⋮") { showPageMenu() })
        root.addView(browserTop, FrameLayout.LayoutParams(-1, 58, Gravity.TOP))
        webView.webViewClient = object : BrowserClient() {
            override fun onPageStarted(view: WebView?, urlString: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, urlString, favicon)
                url.text = urlString ?: ""
            }
            override fun onPageFinished(view: WebView?, urlString: String?) {
                super.onPageFinished(view, urlString)
                url.text = urlString ?: ""
            }
        }
    }

    private fun showHome() {
        home.visibility = View.VISIBLE
        webView.visibility = View.GONE
        browserTop.visibility = View.GONE
        addressBar.setText("")
        addressBar.clearFocus()
        home.requestFocus()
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
        webView.visibility = View.VISIBLE
        browserTop.visibility = View.VISIBLE
        webView.loadUrl(target)
        webView.requestFocus()
    }

    private fun showMainMenu() {
        val items = arrayOf("Избранное", "История", "Загрузки", "Настройки")
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> showBookmarks()
                1 -> showHistory()
                2 -> showDownloads()
                3 -> showSettings()
            }
        }.show()
    }

    private fun showPageMenu() {
        val items = arrayOf("На главную", "Добавить в избранное", "Избранное", "История", "Блокировка рекламы: включена", "Разрешить рекламу на этом сайте", "Настройки")
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> showHome()
                1 -> addBookmark()
                2 -> showBookmarks()
                3 -> showHistory()
                4 -> Toast.makeText(this, "Блокировка включена (базовые правила)", Toast.LENGTH_SHORT).show()
                5 -> Toast.makeText(this, "Исключение для сайта будет добавлено в следующей версии", Toast.LENGTH_SHORT).show()
                6 -> showSettings()
            }
        }.show()
    }

    private fun addBookmark() {
        val url = webView.url ?: return
        bookmarks.add(url)
        prefs.edit().putStringSet("bookmarks", bookmarks).apply()
        Toast.makeText(this, "Добавлено в избранное", Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarks() {
        val values = bookmarks.toTypedArray()
        if (values.isEmpty()) { Toast.makeText(this, "Избранное пока пусто", Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(this).setTitle("Избранное").setItems(values) { _, i -> navigate(values[i]) }.show()
    }

    private fun showHistory() {
        val values = history.distinct().takeLast(50).reversed().toTypedArray()
        if (values.isEmpty()) { Toast.makeText(this, "История пока пуста", Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(this).setTitle("История").setItems(values) { _, i -> navigate(values[i]) }.show()
    }

    private fun showDownloads() {
        Toast.makeText(this, "Загрузки появятся в следующей итерации", Toast.LENGTH_LONG).show()
    }

    private fun showSettings() {
        AlertDialog.Builder(this).setTitle("Настройки")
            .setMessage("arsenaldo 0.1.0\nБлокировка рекламы включена. Настройки фильтров и исключений будут расширены в следующих сборках.")
            .setPositiveButton("ОК", null).show()
    }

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
        if (requestCode == 44 && resultCode == Activity.RESULT_OK) {
            val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) navigate(spoken)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (customView != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { hideCustomView(); return true }
            return super.onKeyDown(keyCode, event)
        }
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (webView.visibility == View.VISIBLE) {
                    if (webView.canGoBack()) webView.goBack() else showHome()
                    return true
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                if (webView.visibility == View.VISIBLE) showPageMenu() else showMainMenu()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (webView.visibility == View.VISIBLE && !browserTop.hasFocus()) {
                    // Let the page receive OK; HTML5 controls generally respond to it.
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onBackPressed() {
        if (customView != null) hideCustomView()
        else if (webView.visibility == View.VISIBLE && webView.canGoBack()) webView.goBack()
        else showHome()
    }

    private fun hideCustomView() {
        customView?.let { root.removeView(it) }
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        webView.visibility = View.VISIBLE
        browserTop.visibility = View.VISIBLE
    }

    private fun rounded(color: Int, radius: Float, stroke: Int, strokeWidth: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = radius
            if (strokeWidth > 0) setStroke(strokeWidth, stroke)
        }

    private open inner class BrowserClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val url = request?.url?.toString() ?: return false
            return if (url.startsWith("intent:")) {
                try { startActivity(Intent.parseUri(url, Intent.URI_INTENT_SCHEME)); true } catch (_: Exception) { true }
            } else false
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val host = request?.url?.host?.lowercase(Locale.ROOT) ?: return null
            if (blockedHosts.any { host == it || host.endsWith(".$it") }) {
                return WebResourceResponse("text/plain", "utf-8", 204, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                history.add(url)
                prefs.edit().putString("history", history.takeLast(200).joinToString("\n")).apply()
            }
        }
    }

    private inner class BrowserChrome : WebChromeClient() {
        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) return
            customView = view
            customViewCallback = callback
            webView.visibility = View.GONE
            browserTop.visibility = View.GONE
            root.addView(view, FrameLayout.LayoutParams(-1, -1))
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }

        override fun onHideCustomView() { hideCustomView() }

        override fun onPermissionRequest(request: PermissionRequest?) {
            // Web permissions are deliberately not granted automatically in this MVP.
            request?.deny()
        }
    }
}
