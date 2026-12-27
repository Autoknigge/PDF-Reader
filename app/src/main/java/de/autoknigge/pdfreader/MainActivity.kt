package de.autoknigge.pdfreader

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.viewpager2.widget.ViewPager2
import java.io.File
import java.util.concurrent.Executors

/** Einfacher PDF-Betrachter: öffnen, blättern, zoomen. */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val URL_HOME = "https://autoknigge.de"
        private const val URL_APPS = "https://autoknigge.de/apps/"
        private const val URL_IMPRINT = "https://autoknigge.de/impressum"
        private const val URL_PRIVACY = "https://autoknigge.de/pdfreader/datenschutz.html"
    }

    private lateinit var adManager: AdManager
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var pager: ViewPager2
    private lateinit var empty: View
    private lateinit var tvTitle: TextView
    private lateinit var tvPage: TextView
    private var adapter: PageAdapter? = null
    private var loading = false
    private var currentTitle = ""

    private lateinit var readBar: View
    private lateinit var btnTheme: TextView
    private var viewMode = 0
    private lateinit var tvReadStatus: TextView
    private lateinit var btnPlayPause: TextView
    private var speaker: Speaker? = null
    private var srcFile: File? = null
    private var srcPages = 0
    private var currentSrc: PdfSource? = null
    private var currentUri: Uri? = null
    private lateinit var library: Library
    private lateinit var recentBox: LinearLayout
    private var ignoreSave = false
    private var searchHlPage = -1

    /** Ein Dialog für alles: PDFs gehen in den Leser, Text, Word, E-Book, Tabellen usw. in den Text-Bildschirm. */
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val type = contentResolver.getType(uri) ?: ""
            val name = try {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: ""
            } catch (e: Exception) {
                ""
            }
            val isPdf = type == "application/pdf" || name.lowercase().endsWith(".pdf")
            val isComic = name.lowercase().endsWith(".cbz") || type == "application/vnd.comicbook+zip" || type == "application/x-cbz"
            if (isComic) {
                startActivity(Intent(this, ComicActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } else if (isPdf) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (ignored: SecurityException) {
                }
                open(uri)
            } else {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (ignored: Exception) {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (ignored2: Exception) {
                    }
                }
                startActivity(Intent(this, TextActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            }
        }
    }

    private val signLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data
        if (res.resultCode == RESULT_OK && uri != null) open(uri)
    }

    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val src = currentSrc
        if (uri != null && src != null) saveCopy(src, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_reader)
        Ui.insets(findViewById(R.id.root))

        library = Library(this)
        recentBox = findViewById(R.id.recentBox)
        pager = findViewById(R.id.pager)
        empty = findViewById(R.id.empty)
        tvTitle = findViewById(R.id.tvTitle)
        tvPage = findViewById(R.id.tvPage)

        readBar = findViewById(R.id.readBar)
        tvReadStatus = findViewById(R.id.tvReadStatus)
        btnPlayPause = findViewById(R.id.btnPlayPause)

        findViewById<View>(R.id.btnBack).setOnClickListener { goBack() }
        findViewById<View>(R.id.btnOpen).setOnClickListener { pick() }
        findViewById<View>(R.id.btnOpenBig).setOnClickListener { pick() }
        findViewById<View>(R.id.btnNewNote).setOnClickListener {
            startActivity(Intent(this, TextActivity::class.java).putExtra(TextActivity.EXTRA_NEW, true))
        }
        findViewById<View>(R.id.btnSpeak).setOnClickListener { startSpeaking() }
        findViewById<View>(R.id.btnReadSettings).setOnClickListener { openReadSettings() }
        findViewById<View>(R.id.btnMore).setOnClickListener { openMoreMenu() }
        btnPlayPause.setOnClickListener { togglePause() }
        findViewById<View>(R.id.btnStopRead).setOnClickListener { speaker?.stop() }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updatePageLabel()
                speaker?.moveTo(position)
                if (!ignoreSave) currentUri?.let { library.setPage(it.toString(), position) }
                if (searchHlPage >= 0 && searchHlPage != position) {
                    searchHlPage = -1
                    if (speaker?.state != Speaker.State.PLAYING) adapter?.setHighlight(-1, null)
                }
            }
        })
        tvPage.setOnClickListener { jumpToPage() }
        btnTheme = findViewById(R.id.btnTheme)
        btnTheme.setOnClickListener { setViewMode((viewMode + 1) % 3) }

        mapOf(
            R.id.tvAbout to URL_HOME,
            R.id.tvMoreApps to URL_APPS,
            R.id.tvPrivacy to URL_PRIVACY,
            R.id.tvImprint to URL_IMPRINT
        ).forEach { (id, url) ->
            findViewById<TextView>(id).apply {
                Ui.underline(this)
                setOnClickListener { Ui.openUrl(this@MainActivity, url) }
            }
        }
        Ui.underline(findViewById(R.id.tvAdSettings))
        val versionParts = (packageManager.getPackageInfo(packageName, 0).versionName ?: "").split(".")
        findViewById<TextView>(R.id.tvVersion).text = versionParts.take(2).joinToString(".")

        showRecents()
        adManager = AdManager(this, findViewById<FrameLayout>(R.id.adContainer), findViewById(R.id.tvAdSettings), true)
        Intro.run(this) {
            adManager.start()
            adManager.loadNative(findViewById(R.id.nativeSlot), 0xFFD4AF37.toInt(), 0xFFF8E7A4.toInt(), 0xFF243A2C.toInt())
            if (savedInstanceState == null) handleIncoming(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    private fun handleIncoming(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) open(uri)
    }

    private fun pick() {
        if (!loading) picker.launch(arrayOf(
            "application/pdf", "text/*", "application/json", "application/xml",
            "application/zip", "application/vnd.comicbook+zip", "application/x-cbz", "application/x-fictionbook+xml",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.oasis.opendocument.text", "application/epub+zip",
            "application/rtf", "application/xhtml+xml",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
            "application/vnd.oasis.opendocument.presentation", "application/vnd.ms-powerpoint", "application/octet-stream"
        ))
    }

    /** Zurück: zuerst vom geöffneten Dokument zum Startbildschirm, dann die App schließen. */
    private fun goBack() {
        if (pager.visibility == View.VISIBLE) {
            releaseSpeaker()
            pager.adapter = null
            adapter?.shutdown()
            adapter = null
            srcFile = null
            srcPages = 0
            currentSrc = null
            currentUri = null
            searchHlPage = -1
            findViewById<View>(R.id.btnMore).visibility = View.GONE
            currentTitle = ""
            pager.visibility = View.GONE
            tvPage.visibility = View.GONE
            btnTheme.visibility = View.GONE
            findViewById<View>(R.id.btnSpeak).visibility = View.GONE
            findViewById<View>(R.id.btnReadSettings).visibility = View.GONE
            empty.visibility = View.VISIBLE
            tvTitle.text = ""
            showRecents()
        } else {
            finish()
        }
    }

    override fun onBackPressed() {
        if (pager.visibility == View.VISIBLE) goBack() else super.onBackPressed()
    }

    private fun open(uri: Uri, password: String? = null, fromRecent: Boolean = false) {
        if (loading) return
        loading = true
        tvTitle.text = "Wird geöffnet …"
        worker.execute {
            val r = runCatching { Docs.prepare(this, uri, password) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading = false
                r.onSuccess {
                    currentUri = uri
                    library.touch(uri.toString(), it.name, it.pages)
                    val start = library.page(uri.toString())
                    ignoreSave = true
                    show(it)
                    if (start in 1 until it.pages) pager.setCurrentItem(start, false)
                    pager.postDelayed({ ignoreSave = false }, 700)
                }.onFailure { e ->
                    if (e is PasswordNeeded) {
                        askPassword(e.name, e.wrong) { pw ->
                            if (pw == null) resetTitle() else open(uri, pw, fromRecent)
                        }
                    } else {
                        resetTitle()
                        if (fromRecent) {
                            library.removeRecent(uri.toString())
                            showRecents()
                            toast("Diese Datei ist nicht mehr verfügbar und wurde aus der Liste entfernt.")
                        } else {
                            toast(e.message ?: "Die PDF konnte nicht geöffnet werden.")
                        }
                    }
                }
            }
        }
    }

    private fun setViewMode(mode: Int) {
        viewMode = mode
        getSharedPreferences("pdfreader", MODE_PRIVATE).edit().putInt("view_mode", mode).apply()
        adapter?.mode = mode
        applyViewMode()
    }

    private fun applyViewMode() {
        btnTheme.text = when (viewMode) {
            1 -> "🌙  Dunkel"
            2 -> "📖  Lesemodus (augenschonend)"
            else -> "☀  Hell"
        }
        pager.setBackgroundColor(
            when (viewMode) {
                1 -> 0xFF0B0B0B.toInt()
                2 -> 0xFF3A3024.toInt()
                else -> 0x00000000
            }
        )
    }

    private fun show(src: PdfSource) {
        releaseSpeaker()
        adapter?.shutdown()
        val width = (resources.displayMetrics.widthPixels * 2).coerceAtMost(2200)
        val a = PageAdapter(src.file, width)
        viewMode = getSharedPreferences("pdfreader", MODE_PRIVATE).getInt("view_mode", 0)
        a.mode = viewMode
        a.onLongPress = { page, fx, fy -> onPageLongPress(page, fx, fy) }
        links?.close()
        val pl = PageLinks(src.file)
        links = pl
        a.onTap = { page, fx, fy -> onPageTap(pl, page, fx, fy) }
        adapter = a
        pager.adapter = a
        srcFile = src.file
        srcPages = src.pages
        currentSrc = src
        findViewById<View>(R.id.btnMore).visibility = View.VISIBLE
        empty.visibility = View.GONE
        pager.visibility = View.VISIBLE
        findViewById<View>(R.id.btnSpeak).visibility = View.VISIBLE
        findViewById<View>(R.id.btnReadSettings).visibility = View.VISIBLE
        ensureSpeaker()
        tvPage.visibility = if (src.pages > 1) View.VISIBLE else View.GONE
        btnTheme.visibility = View.VISIBLE
        applyViewMode()
        currentTitle = src.name
        tvTitle.text = src.name
        updatePageLabel()
    }

    /** Auswahlfenster mit Symbol und größerer Schrift; [checked] markiert den aktuellen Eintrag mit ✓. */
    private fun menuDialog(
        title: String,
        items: List<Pair<String, String>>,
        closeLabel: String,
        checked: Int = -1,
        keepOpen: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        mark: String? = null,
        onPick: (Int) -> Unit
    ) {
        val d = resources.displayMetrics.density
        var sel = checked
        lateinit var dialog: AlertDialog
        val list = android.widget.ListView(this).apply {
            divider = null
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
        }
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(i: Int) = items[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, v: View?, parent: android.view.ViewGroup): View {
                val row = android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    minimumHeight = (56 * d).toInt()
                    setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
                    if (i == sel) setBackgroundColor(0x33D4AF37)
                }
                // Kurzes Symbol links; längere Beschriftung („Seite 6“) steht als kleine Zeile über dem Text.
                val captioned = items[i].first.length > 3
                val label = TextView(this@MainActivity).apply {
                    text = items[i].second
                    textSize = if (captioned) 16f else 19f
                    setTextColor(getColor(R.color.text_hell))
                    if (mark != null) {
                        val sp = android.text.SpannableString(items[i].second)
                        var at = items[i].second.indexOf(mark, ignoreCase = true)
                        while (at >= 0) {
                            sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, at + mark.length, 0)
                            sp.setSpan(
                                android.text.style.BackgroundColorSpan(0x55D4AF37), at, at + mark.length, 0
                            )
                            at = items[i].second.indexOf(mark, at + mark.length, ignoreCase = true)
                        }
                        text = sp
                    }
                }
                if (captioned) {
                    val col = android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    col.addView(TextView(this@MainActivity).apply {
                        text = items[i].first
                        textSize = 13f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setTextColor(getColor(R.color.gold))
                    })
                    col.addView(label)
                    row.addView(col)
                } else {
                    row.addView(TextView(this@MainActivity).apply {
                        text = items[i].first
                        textSize = 24f
                        gravity = android.view.Gravity.CENTER
                        layoutParams = android.widget.LinearLayout.LayoutParams((40 * d).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                    })
                    label.layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    row.addView(label)
                }
                if (i == sel) row.addView(TextView(this@MainActivity).apply {
                    text = "✓"
                    textSize = 22f
                    setTextColor(getColor(R.color.gold))
                })
                return row
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, which, _ ->
            onPick(which)
            if (keepOpen) {
                sel = which
                adapter.notifyDataSetChanged()
            } else {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
                onDismiss?.invoke()
            }
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.gold))
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (6 * d).toInt())
        }
        dialog = AlertDialog.Builder(this)
            .setCustomTitle(titleView)
            .setView(list)
            .setNegativeButton(closeLabel, null)
            .setOnDismissListener { onDismiss?.invoke() }
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.textSize = 17f
    }

    // ---------- Senden und Speichern ----------

    private fun openMoreMenu() {
        val src = currentSrc ?: return
        val uri = currentUri?.toString()
        val page = pager.currentItem
        val marked = uri != null && library.isBookmarked(uri, page)
        val marks = if (uri != null) library.bookmarks(uri) else emptyList()
        // Gleiche Reihenfolge wie im Text-Bildschirm; dateispezifische Punkte stehen ganz unten.
        val e = ArrayList<MenuUi.Entry>()
        e.add(MenuUi.Entry("🔍", "Im Text suchen …") { searchDialog() })
        e.add(MenuUi.Entry("📑", "Inhaltsverzeichnis") { showPdfToc(src) })
        e.add(MenuUi.Entry("🔖", if (marked) "Lesezeichen entfernen (Seite ${page + 1})" else "Lesezeichen setzen (Seite ${page + 1})") { toggleBookmark() })
        if (marks.isNotEmpty()) e.add(MenuUi.Entry("📚", "Lesezeichen anzeigen (${marks.size})") { bookmarkList() })
        e.add(MenuUi.Entry("📝", "Notizen und Zitate") { openPdfNotes(src.name, page) })
        e.add(MenuUi.Entry("📤", "Senden an …") { shareCopy(src) })
        e.add(MenuUi.Entry("💾", "Speichern unter …") { saveAs.launch(Docs.fileNameFor(src.name)) })
        e.add(MenuUi.Entry("🖨", "Drucken") { printPdf(src) })
        // Nur bei PDFs
        e.add(MenuUi.Entry("✏️", "Text bearbeiten (als Word-Datei oder Text)") { pdfToEditableText(src) })
        e.add(MenuUi.Entry("✍", "Unterschreiben / Text …") {
            signLauncher.launch(
                Intent(this, SignActivity::class.java)
                    .putExtra(SignActivity.EXTRA_FILE, src.file.absolutePath)
                    .putExtra(SignActivity.EXTRA_NAME, src.name)
            )
        })
        MenuUi.show(this, src.name, e)
    }

    /** Holt den Text aus der PDF und öffnet ihn im Text-Bildschirm zum Bearbeiten und Speichern als Word-Datei, Text oder PDF. */
    private fun pdfToEditableText(src: PdfSource) {
        toast("Text wird aus der PDF geholt …")
        Thread {
            val r = runCatching {
                PDDocument.load(src.file, "", MemoryUsageSetting.setupMixed(48L * 1024 * 1024)).use { doc ->
                    val st = PDFTextStripper()
                    st.sortByPosition = true
                    val raw = StringBuilder()
                    for (p in 1..doc.numberOfPages) {
                        st.startPage = p
                        st.endPage = p
                        raw.append(st.getText(doc)).append("\n\n")
                    }
                    raw.toString()
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { raw ->
                    val text = tidyPdfText(raw)
                    if (text.isBlank()) {
                        toast("In dieser PDF wurde kein Text gefunden. Bei Scans und Bildern geht das nicht.")
                    } else {
                        val f = java.io.File(cacheDir, "pdf_text.txt")
                        f.writeText(text, Charsets.UTF_8)
                        startActivity(
                            Intent(this, TextActivity::class.java)
                                .putExtra(TextActivity.EXTRA_IMPORT_PATH, f.absolutePath)
                                .putExtra(TextActivity.EXTRA_IMPORT_NAME, src.name)
                        )
                    }
                }.onFailure { toast("Der Text konnte nicht aus der PDF geholt werden.") }
            }
        }.start()
    }

    /** Zeilenumbrüche mitten im Satz zusammenfügen, Silbentrennung am Zeilenende auflösen. */
    private fun tidyPdfText(raw: String): String {
        val lines = raw.replace("\r", "").split("\n")
        val sb = StringBuilder()
        var prev = ""
        for (l0 in lines) {
            val l = l0.trim()
            if (l.isEmpty()) {
                if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.append("\n\n")
                prev = ""
                continue
            }
            if (prev.isNotEmpty()) {
                if (prev.endsWith("-") && l.first().isLowerCase()) {
                    sb.setLength(sb.length - 1)
                } else if (!Regex("[.!?:;»“\"”)]$").containsMatchIn(prev) && l.first().isLowerCase()) {
                    sb.append(' ')
                } else {
                    sb.append('\n')
                }
            }
            sb.append(l)
            prev = l
        }
        return sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun showPdfToc(src: PdfSource) {
        toast("Inhaltsverzeichnis wird gesucht …")
        Thread {
            val items = PdfToc.load(src.file)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (items.isEmpty()) {
                    toast("Diese PDF hat kein Inhaltsverzeichnis.")
                } else {
                    menuDialog("📑  Inhaltsverzeichnis", items.map { "" to ("      ".repeat(it.level.coerceAtMost(3)) + it.title + "  ·  S. " + (it.page + 1)) }, "Schließen") { which ->
                        pager.setCurrentItem(items[which].page, false)
                    }
                }
            }
        }.start()
    }

    private fun openPdfNotes(title: String, page: Int) {
        val id = currentUri?.toString() ?: src0Key(title)
        val key = Notes.key(id)
        startActivity(
            Intent(this, TextActivity::class.java)
                .putExtra(TextActivity.EXTRA_PDFNOTE_KEY, key)
                .putExtra(TextActivity.EXTRA_PDFNOTE_TITLE, title)
                .putExtra(TextActivity.EXTRA_PDFNOTE_PAGE, page)
        )
    }

    private fun src0Key(title: String) = "name:$title"

    // ---------- Lesezeichen und Suche ----------

    private fun toggleBookmark() {
        val uri = currentUri?.toString() ?: return
        val now = library.toggleBookmark(uri, pager.currentItem)
        updatePageLabel()
        toast(if (now) "Lesezeichen gesetzt." else "Lesezeichen entfernt.")
    }

    private fun bookmarkList() {
        val uri = currentUri?.toString() ?: return
        val marks = library.bookmarks(uri)
        if (marks.isEmpty()) return
        menuDialog("📑  Lesezeichen", marks.map { "🔖" to "Seite ${it + 1}" }, "Schließen") { which ->
            pager.setCurrentItem(marks[which], false)
        }
    }

    private fun searchDialog() {
        val sp = ensureSpeaker() ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "Suchwort"
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            textSize = 18f
        }
        val box = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val run = {
            val q = input.text.toString().trim()
            if (q.length < 2) {
                toast("Bitte mindestens 2 Zeichen eingeben.")
            } else {
                toast("Suche …")
                sp.search(q) { hits -> showSearchHits(q, hits) }
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("🔍  Im Text suchen")
            .setView(box)
            .setPositiveButton("Suchen") { _, _ -> run() }
            .setNegativeButton("Abbrechen", null)
            .create()
        input.setOnEditorActionListener { _, _, _ ->
            dialog.dismiss()
            run()
            true
        }
        dialog.show()
        input.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun showSearchHits(q: String, hits: List<Speaker.SearchHit>) {
        if (isFinishing || isDestroyed || currentSrc == null) return
        if (hits.isEmpty()) {
            toast("Nichts gefunden. Bei eingescannten PDFs (nur Bilder) ist keine Textsuche möglich.")
            return
        }
        val title = "🔍  „$q“ – ${if (hits.size >= 150) "über 150" else hits.size.toString()} Treffer"
        menuDialog(title, hits.map { "Seite ${it.page + 1}" to it.snippet }, "Schließen", mark = q) { which ->
            val h = hits[which]
            pager.setCurrentItem(h.page, false)
            searchHlPage = h.page
            pager.post { adapter?.setHighlight(h.page, h.boxes) }
        }
    }

    // ---------- Zuletzt geöffnet ----------

    private fun kindLabel(name: String, kind: String): String {
        val n = name.lowercase()
        return when {
            kind == "comic" || n.endsWith(".cbz") -> "Comic"
            n.endsWith(".docx") || n.endsWith(".odt") || n.endsWith(".rtf") -> "Textdokument"
            n.endsWith(".epub") || n.endsWith(".fb2") -> "E-Book"
            n.endsWith(".xlsx") || n.endsWith(".xlsm") || n.endsWith(".ods") -> "Tabelle"
            n.endsWith(".pptx") || n.endsWith(".ppt") || n.endsWith(".odp") || n.endsWith(".ppsx") -> "Präsentation"
            n.endsWith(".html") || n.endsWith(".htm") -> "Webseite"
            else -> "Textdatei"
        }
    }

    private fun showRecents() {
        recentBox.removeAllViews()
        val list = library.recents()
        if (list.isEmpty()) {
            recentBox.visibility = View.GONE
            return
        }
        recentBox.visibility = View.VISIBLE
        val d = resources.displayMetrics.density
        recentBox.addView(TextView(this).apply {
            text = "🕘  Zuletzt geöffnet"
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.gold))
            setPadding((4 * d).toInt(), 0, 0, (6 * d).toInt())
        })
        for (doc in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_box_dark)
                setPadding((14 * d).toInt(), (8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt())
                isClickable = true
                isFocusable = true
                val lp = LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = (6 * d).toInt()
                layoutParams = lp
                setOnClickListener {
                    if (loading) return@setOnClickListener
                    when (doc.kind) {
                        "text" -> startActivity(Intent(this@MainActivity, TextActivity::class.java).setAction(Intent.ACTION_VIEW)
                            .setData(Uri.parse(doc.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                        "comic" -> startActivity(Intent(this@MainActivity, ComicActivity::class.java)
                            .setData(Uri.parse(doc.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        else -> open(Uri.parse(doc.uri), null, true)
                    }
                }
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(this).apply {
                text = (when (doc.kind) { "text" -> "📝  "; "comic" -> "📚  "; else -> "📄  " }) + doc.name
                textSize = 16f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setTextColor(getColor(R.color.text_hell))
            })
            texts.addView(TextView(this).apply {
                text = if (doc.kind == "pdf" || doc.kind == "comic") (if (doc.pages > 0) "Weiter auf Seite ${doc.page + 1} von ${doc.pages}" else "") else kindLabel(doc.name, doc.kind)
                textSize = 13f
                setTextColor(getColor(R.color.text_gedimmt))
            })
            row.addView(texts)
            row.addView(TextView(this).apply {
                text = "✕"
                textSize = 18f
                gravity = android.view.Gravity.CENTER
                contentDescription = "Aus der Liste entfernen"
                setTextColor(getColor(R.color.text_gedimmt))
                layoutParams = LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt())
                setOnClickListener {
                    library.removeRecent(doc.uri)
                    showRecents()
                }
            })
            recentBox.addView(row)
        }
    }

    /** Druckt über den Android-Druckdienst (Drucker im WLAN, Mopria, Hersteller-Plugins). */
    private fun printPdf(src: PdfSource) {
        val services = packageManager.queryIntentServices(Intent("android.printservice.PrintService"), 0)
        if (services.isEmpty()) {
            menuDialog(
                "🖨  Kein Druckdienst gefunden",
                listOf("🔌" to "Druckeinstellungen öffnen", "📤" to "Mit Drucker-App senden (z. B. Epson iPrint)"),
                "Abbrechen"
            ) { which ->
                if (which == 0) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_PRINT_SETTINGS))
                    } catch (e: ActivityNotFoundException) {
                        toast("Die Druckeinstellungen konnten nicht geöffnet werden.")
                    }
                } else {
                    shareCopy(src)
                }
            }
            return
        }
        val pm = getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
        val file = src.file
        val adapter = object : android.print.PrintDocumentAdapter() {
            override fun onLayout(
                old: android.print.PrintAttributes?, new: android.print.PrintAttributes?,
                cancel: android.os.CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?
            ) {
                if (cancel?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = android.print.PrintDocumentInfo.Builder(Docs.fileNameFor(src.name))
                    .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(src.pages)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out android.print.PageRange>?, dest: android.os.ParcelFileDescriptor,
                cancel: android.os.CancellationSignal?, callback: WriteResultCallback
            ) {
                try {
                    file.inputStream().use { i ->
                        java.io.FileOutputStream(dest.fileDescriptor).use { o -> i.copyTo(o) }
                    }
                    callback.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        pm.print(Docs.fileNameFor(src.name), adapter, null)
    }

    /** Gibt die PDF (bei Passwortschutz: die geschützte Originaldatei) an eine App nach Wahl weiter. */
    private fun shareCopy(src: PdfSource) {
        worker.execute {
            val r = runCatching {
                val dir = File(cacheDir, "lesen/teilen").apply { mkdirs() }
                val f = File(dir, Docs.fileNameFor(src.name))
                src.original.copyTo(f, overwrite = true)
                FileProvider.getUriForFile(this, "$packageName.files", f)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { uri ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        startActivity(Intent.createChooser(send, "Senden an"))
                    } catch (e: ActivityNotFoundException) {
                        toast("Keine App zum Senden gefunden.")
                    }
                }.onFailure { toast("Die PDF konnte nicht weitergegeben werden.") }
            }
        }
    }

    /** Schreibt eine Kopie der PDF an den Ort, den du im Systemdialog gewählt hast. */
    private fun saveCopy(src: PdfSource, target: Uri) {
        worker.execute {
            val r = runCatching {
                val out = contentResolver.openOutputStream(target)
                    ?: throw java.io.IOException("Zieldatei nicht beschreibbar")
                out.use { o -> src.original.inputStream().use { it.copyTo(o, 64 * 1024) } }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { toast("PDF gespeichert.") }
                    .onFailure { toast("Die PDF konnte nicht gespeichert werden.") }
            }
        }
    }

    // ---------- Vorlesen ----------

    /** Ab Android 13 braucht die Benachrichtigung („Pause/Stopp“ beim Vorlesen im Hintergrund) eine Erlaubnis; einmal fragen. */
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("pdfreader", Context.MODE_PRIVATE)
        if (prefs.getBoolean("notif_asked", false)) return
        prefs.edit().putBoolean("notif_asked", true).apply()
        try {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (ignored: Exception) {
        }
    }

    private fun ensureSpeaker(): Speaker? {
        val file = srcFile ?: return null
        if (speaker == null) {
            speaker = Speaker(this, file, srcPages,
                onState = { playing, page -> runOnUiThread { onSpeakState(playing, page) } },
                onInfo = { msg -> runOnUiThread { toast(msg) } },
                onHighlight = { page, boxes -> runOnUiThread { adapter?.setHighlight(page, boxes) } })
            askNotificationPermission()
            ReadService.onToggle = { togglePause() }
            ReadService.onStop = { speaker?.stop() }
        }
        return speaker
    }

    private fun startSpeaking() {
        val s = ensureSpeaker() ?: return
        readBar.visibility = View.VISIBLE
        s.start(pager.currentItem)
    }

    private fun openReadSettings() {
        val s = ensureSpeaker() ?: return
        menuDialog("⚙  Einstellungen", listOf("⏩" to "Vorlesen: Geschwindigkeit", "🗣" to "Vorlesen: Stimme", "🌗" to "Anzeige: Hell, Dunkel, Lesemodus"), "Schließen") { which ->
            when (which) {
                0 -> chooseSpeed(s)
                1 -> chooseVoice(s)
                else -> chooseView()
            }
        }
    }

    private fun chooseView() {
        menuDialog(
            "🌗  Anzeige",
            listOf("☀" to "Hell", "🌙" to "Dunkel", "📖" to "Lesemodus (augenschonend)"),
            "Schließen", viewMode
        ) { which -> setViewMode(which) }
    }

    private fun chooseSpeed(s: Speaker) {
        val labels = arrayOf("Langsam", "Etwas langsamer", "Normal", "Schneller", "Schnell", "Sehr schnell")
        val rates = floatArrayOf(0.7f, 0.85f, 1.0f, 1.25f, 1.5f, 1.8f)
        val current = rates.indices.minByOrNull { kotlin.math.abs(rates[it] - s.rate) } ?: 2
        val icons = arrayOf("🐢", "🚶", "👌", "🏃", "⚡", "🚀")
        menuDialog("⏩  Geschwindigkeit", labels.indices.map { icons[it] to labels[it] }, "Abbrechen", current) { which ->
            s.setRate(rates[which])
        }
    }

    private fun chooseVoice(s: Speaker) {
        if (!s.isReady()) {
            toast("Sprachausgabe wird noch geladen – bitte gleich noch einmal.")
            return
        }
        val voices = s.germanVoices()
        if (voices.isEmpty()) {
            toast("Keine deutsche Stimme gefunden. Du kannst in den Android-Einstellungen unter „Sprachausgabe“ eine installieren.")
            return
        }
        // Während der Auswahl nicht weiterlesen, damit man die Proben hört.
        val wasPlaying = s.state == Speaker.State.PLAYING
        if (wasPlaying) s.pause()
        val labels = voices.mapIndexed { i, v ->
            val quality = when {
                v.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH -> " · sehr gut"
                v.quality >= android.speech.tts.Voice.QUALITY_HIGH -> " · gut"
                else -> ""
            }
            val land = when (v.locale.country) {
                "AT" -> " (Österreich)"
                "CH" -> " (Schweiz)"
                else -> ""
            }
            "Stimme ${i + 1}$quality$land"
        }.toTypedArray()
        val current = voices.indexOfFirst { it.name == s.currentVoiceName() }
        menuDialog(
            "🗣  Stimme – antippen zum Anhören", labels.map { "🔈" to it }, "Fertig", current, keepOpen = true,
            onDismiss = { if (wasPlaying) s.resume() }
        ) { which ->
            s.setVoice(voices[which].name)
            s.preview()
        }
    }

    /** Lang auf eine Seitenstelle gedrückt: erkannten Absatz markieren und Auswahl anbieten. */
    private var links: PageLinks? = null

    /** Tippt jemand auf einen Weblink der PDF, wird er nach Rückfrage im Browser geöffnet. */
    private fun onPageTap(pl: PageLinks, page: Int, fx: Float, fy: Float) {
        Thread {
            val hit = pl.forPage(page).firstOrNull { fx >= it.l && fx <= it.r && fy >= it.t && fy <= it.b } ?: return@Thread
            val uri = try { Uri.parse(hit.url) } catch (e: Exception) { return@Thread }
            val scheme = uri.scheme?.lowercase() ?: return@Thread
            if (scheme != "http" && scheme != "https" && scheme != "mailto") return@Thread
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("Link öffnen?")
                    .setMessage(hit.url)
                    .setPositiveButton("Öffnen") { _, _ ->
                        try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (e: Exception) { toast("Dafür gibt es keine passende App.") }
                    }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
        }.start()
    }

    private fun onPageLongPress(page: Int, fx: Float, fy: Float) {
        val s = ensureSpeaker() ?: return
        s.locate(page, fx, fy) { loc ->
            if (loc == null) {
                toast("Hier wurde kein Text erkannt. Bei Bildern oder Scans ist kein Vorlesen möglich.")
                return@locate
            }
            adapter?.setHighlight(page, loc.boxes)
            menuDialog(
                "Textstelle",
                listOf("▶️" to "Ab hier vorlesen", "📝" to "Nur diesen Absatz vorlesen", "📄" to "Nur diese Seite vorlesen",
                    "📋" to "Absatz kopieren", "📋" to "Ab hier bis Seitenende kopieren", "📋" to "Ganze Seite kopieren",
                    "💬" to "Absatz als Zitat merken"),
                "Abbrechen",
                onDismiss = {
                    // Auswahl ohne Vorlesen: Markierung wieder entfernen.
                    if (speaker?.state != Speaker.State.PLAYING) adapter?.setHighlight(-1, null)
                }
            ) { which ->
                if (which >= 3) {
                    val (from, to) = when (which) {
                        3, 6 -> loc.paraFirst to loc.paraLast
                        4 -> loc.paraFirst to Int.MAX_VALUE
                        else -> 0 to Int.MAX_VALUE
                    }
                    s.textRange(page, from, to) { txt ->
                        if (txt.isEmpty()) {
                            toast("Hier wurde kein Text erkannt.")
                        } else {
                            if (which == 6) {
                                val id = currentUri?.toString() ?: ("name:" + currentTitle)
                                val ok = Notes.addQuote(this, Notes.key(id), txt, currentTitle.removeSuffix(".pdf"), page + 1)
                                toast(if (ok) "Zitat gemerkt (Menü ⋮, Notizen zu dieser PDF)." else "Das Zitat konnte nicht gespeichert werden.")
                            } else {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("PDF-Text", txt))
                                toast("Kopiert: ${txt.length} Zeichen")
                            }
                        }
                    }
                    return@menuDialog
                }
                readBar.visibility = View.VISIBLE
                when (which) {
                    0 -> s.startFrom(page, loc.block, Speaker.Scope.DOCUMENT, Int.MAX_VALUE)
                    1 -> s.startFrom(page, loc.paraFirst, Speaker.Scope.PARAGRAPH, loc.paraLast)
                    else -> s.startFrom(page, 0, Speaker.Scope.PAGE, Int.MAX_VALUE)
                }
            }
        }
    }

    private fun togglePause() {
        val s = speaker ?: return
        if (s.state == Speaker.State.PLAYING) s.pause() else s.resume()
    }

    private fun onSpeakState(playing: Boolean, page: Int) {
        val s = speaker
        if (playing && page != pager.currentItem) pager.setCurrentItem(page, false)
        when (s?.state) {
            Speaker.State.PLAYING -> ReadService.show(applicationContext, true, "Seite ${page + 1} wird vorgelesen")
            Speaker.State.PAUSED -> ReadService.show(applicationContext, false, "Pause – Seite ${page + 1}")
            else -> ReadService.hide(applicationContext)
        }
        btnPlayPause.text = if (playing) "⏸" else "▶"
        btnPlayPause.contentDescription = if (playing) "Pause" else "Weiter"
        when (s?.state) {
            Speaker.State.PLAYING -> tvReadStatus.text = "Seite ${page + 1} wird vorgelesen"
            Speaker.State.PAUSED -> tvReadStatus.text = "Pause – Seite ${page + 1}"
            else -> readBar.visibility = View.GONE
        }
    }

    private fun releaseSpeaker() {
        speaker?.release()
        speaker = null
        ReadService.onToggle = null
        ReadService.onStop = null
        ReadService.hide(applicationContext)
        readBar.visibility = View.GONE
    }

    private fun updatePageLabel() {
        val total = adapter?.itemCount ?: 0
        if (total > 0) {
            val mark = currentUri?.let { library.isBookmarked(it.toString(), pager.currentItem) } == true
            tvPage.text = "${pager.currentItem + 1} / $total" + if (mark) "  🔖" else ""
        }
    }

    private fun jumpToPage() {
        val total = adapter?.itemCount ?: return
        if (total <= 1) return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1 – $total"
        }
        val box = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Zu Seite springen")
            .setView(box)
            .setPositiveButton("Los") { _, _ ->
                val n = input.text.toString().toIntOrNull()
                if (n != null && n in 1..total) pager.setCurrentItem(n - 1, false)
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun askPassword(name: String, wrong: Boolean, onResult: (String?) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Passwort"
        }
        val box = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Passwort eingeben")
            .setMessage(if (wrong) "Das Passwort stimmt nicht. Bitte noch einmal versuchen." else "„$name“ ist mit einem Passwort geschützt.")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Öffnen") { _, _ -> onResult(input.text.toString()) }
            .setNegativeButton("Abbrechen") { _, _ -> onResult(null) }
            .show()
    }

    private fun resetTitle() {
        tvTitle.text = currentTitle
    }

    private fun toast(text: String) =
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()

    override fun onPause() {
        // Vorlesen läuft im Hintergrund weiter (ReadService); nur die Werbung pausiert
        adManager.pause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        adManager.resume()
        if (::recentBox.isInitialized && ::library.isInitialized) showRecents()
        val ctx: Context = applicationContext
        worker.execute { Docs.cleanup(ctx) }
    }

    override fun onDestroy() {
        releaseSpeaker()
        adManager.destroy()
        adapter?.shutdown()
        links?.close()
        worker.shutdown()
        super.onDestroy()
    }
}
