package io.github.biker82.picplain

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Prüft die App auf einem echten Android. a_ und b_ laufen in getrennten Aufrufen (siehe test.sh),
 * damit dazwischen der App-Prozess beendet wird.
 */
@RunWith(AndroidJUnit4::class)
class AppTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var scenario: ActivityScenario<MainActivity>

    @get:Rule
    val test = TestName()

    @Before
    fun start() {
        scenario = if (test.methodName.startsWith("c_")) {
            ActivityScenario.launch(
                Intent(Intent.ACTION_VIEW)
                    .setClass(context, MainActivity::class.java)
                    .setDataAndType(uri("kalt.png", png()), "image/png")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } else {
            ActivityScenario.launch(MainActivity::class.java)
        }
        waitFor("document.readyState === 'complete' && !!window.picPlainIncoming")
        SystemClock.sleep(1500)
    }

    // Kein scenario.close(): Die Tests enden im Hintergrund, und jeder läuft in einem eigenen Prozess

    @Test
    fun opensSavesAndPastes() {
        js("document.getElementById('tbNew').click()")

        // „Öffnen mit“: Bild auf leerem Blatt, danach Rückfrage erst bei geänderter Zeichnung
        openWith("bild.png", "image/png", png())
        waitFor("$OBJECTS === 1")
        openWith("zwei.png", "image/png", png())
        waitFor("$OBJECTS === 1 && $TOASTS.includes('Bild geöffnet')")
        openWith("form.svg", "image/svg+xml", SVG.toByteArray())
        waitFor("$OBJECTS === 2")
        shot("svg")

        // Speichern über den Android-Dialog
        for (format in listOf("png", "pdf")) {
            js("document.getElementById('tbSave').click()")
            js(
                "{const f = document.getElementById('exportFormat'); f.value = '$format'; f.dispatchEvent(new Event('change'));" +
                    "document.getElementById('exportFilename').value = 'apptest'; document.getElementById('btnConfirmExport').click()}"
            )
            val save = device.wait(Until.findObject(By.res("android", "button1")), 30_000)
            assertTrue("Kein Speichern-Dialog [${focus()}]", save != null)
            shot("speichern_$format")
            save.click()
            waitFor("$TOASTS.includes('Gespeichert: apptest.$format')")
            val listing = device.executeShellCommand("find /sdcard/Download /sdcard/Documents /sdcard -maxdepth 1 -name apptest*.$format -size +0")
            assertTrue("apptest.$format fehlt: $listing", listing.contains("apptest"))
        }

        // Bild aus der Zwischenablage einer anderen App
        val clip = ClipData.newUri(context.contentResolver, "Bild", uri("clip.png", png()))
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        js("document.getElementById('tbPaste').click()")
        waitFor("$OBJECTS === 3")

        // Geänderte Zeichnung: Rückfrage, dann PDF ohne Internet
        openWith("seite.pdf", "application/pdf", pdf())
        waitFor("document.getElementById('modalIncoming').classList.contains('active')")
        shot("rueckfrage")
        js("document.getElementById('btnIncomingNew').click()")
        waitFor("document.getElementById('modalPdfPages').classList.contains('active')")
        // Der Text muss auf der Seite stehen, nicht nur ein leeres Blatt
        waitFor(
            "[...document.querySelectorAll('#pdfPageGrid canvas')].some(c => " +
                "c.getContext('2d').getImageData(0, 0, c.width, c.height).data.some((v, i) => i % 4 === 0 && v < 100))"
        )
        shot("pdf")

        // Zurück-Taste schließt erst das Fenster, dann geht die App in den Hintergrund
        device.pressBack()
        waitFor("!document.getElementById('modalPdfPages').classList.contains('active')")
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.pkg(context.packageName)), 5000))
    }

    @Test
    fun layoutCameraAndShare() {
        // Oberfläche beginnt unter der Statusleiste und endet über der Navigationsleiste
        scenario.onActivity { activity ->
            val insets = activity.window.decorView.rootWindowInsets
                .getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            val at = IntArray(2).also { activity.webView.getLocationOnScreen(it) }
            val screen = activity.windowManager.currentWindowMetrics.bounds
            assertTrue("Leisten ${insets.top}/${insets.bottom}", insets.top > 0 && insets.bottom > 0)
            assertEquals("oben", insets.top, at[1])
            assertEquals("unten", screen.height() - insets.bottom, at[1] + activity.webView.height)
        }

        // Scanner zeigt das Kamerabild (Erlaubnis erteilt test.sh)
        js("document.getElementById('tbScan').click()")
        waitFor("document.getElementById('camVideo').videoWidth > 0")
        device.pressBack()
        waitFor("!document.querySelector('.modal-overlay.active')")

        // Teilen öffnet die Auswahl von Android
        openWith("bild.png", "image/png", png())
        waitFor("$OBJECTS > 0")
        js("document.getElementById('tbSave').click(); document.getElementById('btnShareExport').click()")
        val chooser = device.wait(Until.gone(By.pkg(context.packageName).depth(0)), 15_000)
        val front = device.currentPackageName
        assertTrue("Teilen-Auswahl fehlt, vorn ist $front ($chooser)", front == "android" || "intentresolver" in front)
    }

    /** Viele große Fotos bleiben bedienbar, und der Fang rastet auch unter dem Finger ein. */
    @Test
    fun manyPhotosAndSnap() {
        js("document.getElementById('tbNew').click()")
        for (n in 1..12) {
            val clip = ClipData.newUri(context.contentResolver, "Foto", uri("foto$n.jpg", photo(n)))
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            js("document.getElementById('tbPaste').click()")
            waitFor("$OBJECTS === $n")
        }
        // Vorschauen: zusammen höchstens etwa 32 Millionen Bildpunkte
        js(
            "Promise.all($PHOTOS.map(p => new Promise(r => { const i = new Image(); i.onload = () => r(i.naturalWidth * i.naturalHeight); i.src = p; })))" +
                ".then(a => { window.photoPixels = a.reduce((x, y) => x + y, 0); })"
        )
        waitFor("window.photoPixels > 0 && window.photoPixels < 40e6")
        shot("fotos")

        js("document.getElementById('tbNew').click()")
        waitFor("$OBJECTS === 0")
        js("if (document.getElementById('btn-snap').getAttribute('aria-pressed') !== 'true') document.getElementById('btn-snap').click()")
        js("document.querySelector('[data-tool=rect]').click()")
        val at = IntArray(2)
        var size = 0 to 0
        scenario.onActivity { it.webView.getLocationOnScreen(at); size = it.webView.width to it.webView.height }
        device.swipe(at[0] + size.first * 31 / 100, at[1] + size.second * 41 / 100, at[0] + size.first * 67 / 100, at[1] + size.second * 58 / 100, 30)
        waitFor("$OBJECTS === 1")
        waitFor(
            "['x', 'y', 'width', 'height'].every(k => { const v = +document.querySelector('.vec-obj rect').getAttribute(k); return v > 0 && v % 20 === 0; })"
        )
        shot("fang")
    }

    @Test
    fun a_drawsThenGoesHome() {
        js("document.getElementById('tbNew').click()")
        openWith("form.svg", "image/svg+xml", SVG.toByteArray())
        waitFor("$OBJECTS === 2")
        val clip = ClipData.newUri(context.contentResolver, "Bild", uri("clip.png", png()))
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        js("document.getElementById('tbPaste').click()")
        waitFor("$OBJECTS === 3")
        SystemClock.sleep(300)
        device.pressHome()
        SystemClock.sleep(1500)
    }

    @Test
    fun b_restoresDrawing() {
        waitFor("$OBJECTS === 3 && $PHOTOS.length === 1 && $PHOTOS.every(p => p.startsWith('blob:'))")
        js("{const i = new Image(); i.onload = () => { window.photoWidth = i.naturalWidth; }; i.src = $PHOTOS[0]}")
        waitFor("window.photoWidth === 300")
        shot("wiederhergestellt")
    }

    /** App war beendet, „Öffnen mit“ startet sie: letzte Zeichnung bleibt unangetastet, bis gefragt wurde. */
    @Test
    fun c_opensFileOnColdStart() {
        waitFor("document.getElementById('modalIncoming').classList.contains('active')")
        assertEquals("3", js(OBJECTS))
        js("document.getElementById('btnIncomingNew').click()")
        waitFor("$OBJECTS === 1")
    }

    // ---------- Hilfen ----------

    private fun js(code: String): String {
        val done = CountDownLatch(1)
        var result = ""
        scenario.onActivity { it.webView.evaluateJavascript(code) { r -> result = r; done.countDown() } }
        assertTrue("Keine Antwort auf $code", done.await(45, TimeUnit.SECONDS))
        return result
    }

    private fun waitFor(condition: String) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < end) {
            if (js("!!($condition)") == "true") return
            SystemClock.sleep(100)
        }
        shot("fehler")
        assertEquals("$condition [${focus()}]", "true", js("JSON.stringify([$OBJECTS, $TOASTS, navigator.userAgent])"))
    }

    private fun focus() = device.executeShellCommand("dumpsys window").lines()
        .filter { "mCurrentFocus" in it || "mFocusedApp" in it }.joinToString { it.trim() }

    private fun uri(name: String, data: ByteArray) =
        File(context.cacheDir, "export/test/$name").let {
            it.parentFile!!.mkdirs()
            it.writeBytes(data)
            FileProvider.getUriForFile(context, "${context.packageName}.files", it)
        }

    private fun openWith(name: String, type: String, data: ByteArray) {
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri(name, data), type)
                .setPackage(context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        SystemClock.sleep(1000)
    }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(37, 99, 235))
        return java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** 12 Megapixel wie aus der Handykamera, jedes Mal ein anderes Bild */
    private fun photo(n: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.HSVToColor(floatArrayOf(n * 29f, 0.6f, 0.9f)))
        Canvas(bitmap).drawText("Foto $n", 600f, 1700f, Paint().apply { textSize = 900f })
        return java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it); bitmap.recycle() }.toByteArray()
    }

    private fun pdf(): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(300, 400, 1).create())
        val canvas: Canvas = page.canvas
        canvas.drawText("PicPlain", 40f, 80f, Paint().apply { textSize = 40f })
        doc.finishPage(page)
        return java.io.ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }

    private fun shot(name: String) {
        SystemClock.sleep(300)
        device.executeShellCommand("mkdir -p /sdcard/Pictures/apptest")
        device.executeShellCommand("screencap -p /sdcard/Pictures/apptest/$name.png")
    }

    private companion object {
        const val OBJECTS = "document.querySelectorAll('g.vec-obj').length"
        const val PHOTOS = "[...document.querySelectorAll('#drawing-layer image')].map(i => i.getAttribute('href') || '')"
        const val TOASTS = "[...document.querySelectorAll('.toast')].map(t => t.textContent).join()"
        const val SVG = "<svg xmlns='http://www.w3.org/2000/svg' width='300' height='400'>" +
            "<rect x='30' y='40' width='120' height='120' fill='#ef4444'/><circle cx='190' cy='260' r='70' fill='#2563eb'/></svg>"
    }
}
