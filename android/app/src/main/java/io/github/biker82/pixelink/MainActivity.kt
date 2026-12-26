package io.github.biker82.pixelink

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Zeigt die Oberfläche aus assets/index.html und verbindet sie mit Dateien, Kamera und Zwischenablage. */
class MainActivity : ComponentActivity() {

    lateinit var webView: WebView
        private set
    private lateinit var topBar: View
    private lateinit var bottomBar: View

    private val incomingDir by lazy { File(cacheDir, "incoming").apply { mkdirs() } }
    private val exportDir by lazy { File(cacheDir, "export").apply { mkdirs() } }

    /** Von außen geöffnete Datei als JSON, bis die Oberfläche sie abholt. */
    private val incoming = AtomicReference<String?>()

    /** Zuletzt von der Oberfläche übergebene Datei. */
    @Volatile
    private var exportFile: File? = null

    private var chooserCallback: ValueCallback<Array<Uri>>? = null
    private var cameraRequest: PermissionRequest? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        chooserCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        chooserCallback = null
    }

    private val savePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = result.data?.data
        if (result.resultCode == RESULT_OK && target != null) writeExport(target) else exportDone("cancelled")
    }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraRequest?.let { if (granted) it.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else it.deny() }
        cameraRequest = null
        if (!granted) toast("Ohne Kamera-Erlaubnis kannst du im Scanner ein vorhandenes Foto auswählen")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exportFile = savedInstanceState?.getString(KEY_EXPORT)?.let(::File)
        if (savedInstanceState == null) {
            cleanUp()
            receive(intent)
        }
        buildLayout()
        checkWebViewVersion()
        onBackPressedDispatcher.addCallback(this) {
            js("!!(window.pixelInkBack && pixelInkBack())") { if (it != "true") moveTaskToBack(true) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_EXPORT, exportFile?.path)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    // ---------- Aufbau ----------

    private fun buildLayout() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Ab Android 15 ohnehin durchsichtig, davor hier
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        topBar = View(this)
        bottomBar = View(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        webView = createWebView()
        root.addView(topBar, LinearLayout.LayoutParams.MATCH_PARENT, 0)
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomBar, LinearLayout.LayoutParams.MATCH_PARENT, 0)
        setContentView(root)

        // Die Oberfläche endet an Statusleiste, Navigationsleiste, Kameraloch und Tastatur
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            root.setPadding(bars.left, 0, bars.right, 0)
            topBar.layoutParams = topBar.layoutParams.apply { height = bars.top }
            bottomBar.layoutParams = bottomBar.layoutParams.apply { height = bars.bottom }
            WindowInsetsCompat.CONSUMED
        }
        webView.loadUrl(START_URL)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = true // für die im Dateidialog gewählten Dateien
        settings.mediaPlaybackRequiresUserGesture = false // Kamerabild im Scanner
        settings.textZoom = 100
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addJavascriptInterface(Bridge(), "PixelInkNative")
        webViewClient = Client()
        webChromeClient = Chrome()
    }

    private fun checkWebViewVersion() {
        val version = WebView.getCurrentWebViewPackage()?.versionName ?: return
        val major = version.substringBefore('.').toIntOrNull() ?: return
        if (major >= MIN_WEBVIEW) return
        AlertDialog.Builder(this)
            .setTitle("Bitte aktualisieren")
            .setMessage(
                "Pixel Ink braucht eine neuere Version von „Android System WebView“ (mindestens $MIN_WEBVIEW, " +
                    "installiert ist $major). Du kannst sie im Play Store aktualisieren."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- Dateien von außen ----------

    private fun receive(intent: Intent) {
        // Aus „Letzte Apps“ gestartet: Die Datei von damals nicht noch einmal öffnen
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        } ?: return
        // Nur echte Freigaben anderer Apps, keine Pfade auf eigene Dateien
        if (uri.scheme != "content") return
        val hint = intent.type
        thread {
            val json = JSONObject()
            try {
                val name = displayName(uri)
                val type = contentResolver.getType(uri)?.takeUnless { '*' in it || it == "application/octet-stream" }
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                    ?: hint.orEmpty()
                json.put("id", store(uri)).put("name", name).put("type", type)
            } catch (e: Exception) {
                Log.w(TAG, "Datei nicht lesbar", e)
                json.put("error", true)
            }
            incoming.set(json.toString())
            runOnUiThread { js("window.pixelInkIncoming && pixelInkIncoming()") }
        }
    }

    private fun displayName(uri: Uri): String {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Datei"
    }

    private fun store(uri: Uri): String {
        val id = UUID.randomUUID().toString()
        val input = contentResolver.openInputStream(uri) ?: error("Kein Zugriff")
        input.use { from -> File(incomingDir, id).outputStream().use { from.copyTo(it) } }
        return id
    }

    private fun cleanUp() {
        incomingDir.listFiles()?.forEach { it.delete() }
        // Geteilte Dateien liest die andere App eventuell erst später
        val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        exportDir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    // ---------- Speichern ----------

    private fun writeExport(target: Uri) {
        val source = exportFile
        thread {
            val ok = try {
                contentResolver.openOutputStream(target, "wt")!!.use { out -> source!!.inputStream().use { it.copyTo(out) } }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Speichern fehlgeschlagen", e)
                false
            }
            runOnUiThread { exportDone(if (ok) "saved" else "error") }
        }
    }

    private fun exportDone(result: String) = js("window.pixelInkExportDone && pixelInkExportDone('$result')")

    private fun exportUri() = FileProvider.getUriForFile(this, "$packageName.files", exportFile!!)

    // ---------- Verbindung zur Oberfläche ----------

    private fun js(code: String, done: ValueCallback<String>? = null) = webView.evaluateJavascript(code, done)

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    /** Wird aus web/app.js aufgerufen, immer auf einem Hintergrund-Thread. */
    private inner class Bridge {

        @JavascriptInterface
        fun ready() = runOnUiThread { reportFullyDrawn() }

        @JavascriptInterface
        fun takeIncoming(): String? = incoming.getAndSet(null)

        @JavascriptInterface
        fun beginFile(name: String): Boolean = try {
            // Eigener Ordner je Datei: der Name bleibt lesbar und überschreibt nichts
            val dir = File(exportDir, UUID.randomUUID().toString()).apply { mkdirs() }
            val safe = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").takeLast(120)
            exportFile = File(dir, safe).apply { writeBytes(ByteArray(0)) }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Zwischendatei", e)
            false
        }

        @JavascriptInterface
        fun appendFile(data: String): Boolean = try {
            exportFile!!.appendBytes(Base64.decode(data, Base64.DEFAULT))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Zwischendatei", e)
            false
        }

        @JavascriptInterface
        fun saveFile(mime: String) = runOnUiThread {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, exportFile!!.name)
            try {
                savePicker.launch(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Kein Speichern-Dialog", e)
                exportDone("error")
            }
        }

        @JavascriptInterface
        fun shareFile(mime: String) = runOnUiThread {
            val uri = exportUri()
            val send = Intent(Intent.ACTION_SEND)
                .setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(null, uri)
            startActivity(Intent.createChooser(send, null))
        }

        @JavascriptInterface
        fun copyText(text: String): Boolean = try {
            clipboard().setPrimaryClip(ClipData.newPlainText("Pixel Ink", text))
            true
        } catch (e: RuntimeException) { // zu groß für die Zwischenablage
            Log.w(TAG, "Kopieren", e)
            false
        }

        @JavascriptInterface
        fun copyImage() = clipboard().setPrimaryClip(ClipData.newUri(contentResolver, "Pixel Ink", exportUri()))

        /** {image, type} mit einer Datei unter /incoming/, {text} oder {} */
        @JavascriptInterface
        fun readClipboard(): String {
            val json = JSONObject()
            try {
                val clip = clipboard().primaryClip ?: return "{}"
                val item = clip.getItemAt(0)
                val uri = item.uri
                val type = uri?.let { contentResolver.getType(it) } ?: imageType(clip.description)
                if (uri != null && uri.scheme == "content" && type?.startsWith("image/") == true) {
                    json.put("image", store(uri)).put("type", type)
                } else {
                    item.text?.let { json.put("text", it.toString()) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Einfügen", e)
            }
            return json.toString()
        }

        @JavascriptInterface
        fun setBars(top: String, bottom: String, dark: Boolean) = runOnUiThread {
            topBar.setBackgroundColor(cssColor(top))
            bottomBar.setBackgroundColor(cssColor(bottom))
            window.decorView.setBackgroundColor(cssColor(bottom))
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }

        private fun clipboard() = getSystemService(ClipboardManager::class.java)

        private fun imageType(d: ClipDescription) =
            (0 until d.mimeTypeCount).map(d::getMimeType).firstOrNull { it.startsWith("image/") }

        /** "rgb(17, 24, 39)" */
        private fun cssColor(css: String): Int {
            val (r, g, b) = Regex("\\d+").findAll(css).map { it.value.toInt() }.toList()
                .takeIf { css.startsWith("rgb") && it.size >= 3 } ?: return Color.GRAY
            return Color.rgb(r, g, b)
        }
    }

    // ---------- WebView ----------

    private inner class Client : WebViewClient() {

        private val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this@MainActivity))
            .addPathHandler("/incoming/") { id ->
                val file = File(incomingDir, id)
                if (file.parentFile == incomingDir && file.isFile) {
                    WebResourceResponse("application/octet-stream", null, file.inputStream())
                } else {
                    null
                }
            }
            .build()

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
            loader.shouldInterceptRequest(request.url)

        // Die Oberfläche verlässt ihre Seite nie
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        // Bei Speichermangel beendet Android die Anzeige: neu aufbauen, der letzte Stand kommt zurück
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recreate()
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {

        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams
        ): Boolean {
            chooserCallback?.onReceiveValue(null)
            chooserCallback = callback
            val pdf = params.acceptTypes.any { "pdf" in it }
            val intent = Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(if (pdf) "*/*" else "image/*")
            if (pdf) intent.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf"))
            try {
                filePicker.launch(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Kein Dateidialog", e)
                chooserCallback = null
                toast("Keine App zum Auswählen von Dateien gefunden")
                return false
            }
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE !in request.resources) {
                request.deny()
            } else if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
            } else {
                cameraRequest = request
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }

        // Scanner geschlossen, bevor die Erlaubnis beantwortet war
        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (cameraRequest == request) cameraRequest = null
        }
    }

    private companion object {
        const val TAG = "PixelInk"
        const val KEY_EXPORT = "export"
        const val START_URL = "https://${WebViewAssetLoader.DEFAULT_DOMAIN}/assets/index.html"
        const val MIN_WEBVIEW = 111 // color-mix() in der Oberfläche
    }
}
