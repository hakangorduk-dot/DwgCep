package com.dwgcep.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.provider.OpenableColumns
import android.view.View
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var cadCanvas: CadCanvasView
    private lateinit var ifc3dView: Ifc3DView
    private lateinit var tvFileName: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvEmptyHint: TextView
    private lateinit var hudContainer: LinearLayout
    private lateinit var tvMeasureInfo: TextView
    private lateinit var btnHudUndo: Button
    private lateinit var btnHudClear: Button
    private lateinit var progressOverlay: LinearLayout
    private lateinit var tvProgressText: TextView
    private lateinit var btnMeasure: Button
    private lateinit var btnArea: Button
    private lateinit var btnCoord: Button
    private lateinit var btnInspect: Button
    private lateinit var btnPointNames: Button
    private lateinit var cadInspectCard: LinearLayout
    private lateinit var tvCadInspectLayer: TextView
    private lateinit var tvCadInspectDetail: TextView
    private var inspectedLayerName: String? = null
    private lateinit var ifcHudBar: LinearLayout
    private lateinit var ifcClipBar: LinearLayout
    private lateinit var tvClipLabel: TextView
    private lateinit var seekClipZ: SeekBar
    private lateinit var ifcInfoBar: LinearLayout
    private lateinit var tvIfcElemTitle: TextView
    private lateinit var tvIfcElemSub: TextView
    private lateinit var btnClipAxis: Button
    private lateinit var btnIfcShowAll: Button
    private var selectedIfcGroup: IfcMeshGroup? = null
    private var currentClipAxis: Int = 0 // 0=Z, 1=X, 2=Y

    private var currentDxfFile: File? = null
    private var currentSourceDwgFile: File? = null
    private var currentBaseName: String = "cizim"
    private var pendingBatchUris: List<Uri> = emptyList()
    private var selectedTargetDxfVersion: Int = 2000
    private var lastSearchQuery: String = ""

    private val trLocale = Locale("tr", "TR")

    private val openSingleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            handleIncomingUri(uri)
        }
    }

    private val openBatchFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            pendingBatchUris = uris
            Toast.makeText(this, "DXF dosyalarının kaydedileceği klasörü seçin", Toast.LENGTH_LONG).show()
            pickBatchOutputFolderLauncher.launch(null)
        }
    }

    private val pickBatchOutputFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null && pendingBatchUris.isNotEmpty()) {
            runBatchConversion(pendingBatchUris, treeUri)
        }
        pendingBatchUris = emptyList()
    }

    private val saveDxfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/dxf")
    ) { destUri ->
        val src = currentDxfFile
        if (destUri != null && src != null && src.exists()) {
            lifecycleScope.launch {
                showLoading("DXF kaydediliyor...")
                val ok = withContext(Dispatchers.IO) {
                    try {
                        contentResolver.openOutputStream(destUri)?.use { out ->
                            FileInputStream(src).use { it.copyTo(out) }
                        }
                        true
                    } catch (_: Throwable) {
                        false
                    }
                }
                hideLoading()
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "DXF başarıyla kaydedildi" else "DXF kaydedilemedi",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        cadCanvas = findViewById(R.id.cadCanvas)
        ifc3dView = findViewById(R.id.ifc3dView)
        tvFileName = findViewById(R.id.tvFileName)
        tvStatus = findViewById(R.id.tvStatus)
        tvEmptyHint = findViewById(R.id.tvEmptyHint)
        hudContainer = findViewById(R.id.hudContainer)
        tvMeasureInfo = findViewById(R.id.tvMeasureInfo)
        btnHudUndo = findViewById(R.id.btnHudUndo)
        btnHudClear = findViewById(R.id.btnHudClear)
        progressOverlay = findViewById(R.id.progressOverlay)
        tvProgressText = findViewById(R.id.tvProgressText)
        btnMeasure = findViewById(R.id.btnMeasure)
        btnArea = findViewById(R.id.btnArea)
        btnCoord = findViewById(R.id.btnCoord)
        btnInspect = findViewById(R.id.btnInspect)
        btnPointNames = findViewById(R.id.btnPointNames)
        cadInspectCard = findViewById(R.id.cadInspectCard)
        tvCadInspectLayer = findViewById(R.id.tvCadInspectLayer)
        tvCadInspectDetail = findViewById(R.id.tvCadInspectDetail)
        ifcHudBar = findViewById(R.id.ifcHudBar)
        ifcClipBar = findViewById(R.id.ifcClipBar)
        tvClipLabel = findViewById(R.id.tvClipLabel)
        seekClipZ = findViewById(R.id.seekClipZ)
        ifcInfoBar = findViewById(R.id.ifcInfoBar)
        tvIfcElemTitle = findViewById(R.id.tvIfcElemTitle)
        tvIfcElemSub = findViewById(R.id.tvIfcElemSub)
        btnClipAxis = findViewById(R.id.btnClipAxis)
        btnIfcShowAll = findViewById(R.id.btnIfcShowAll)

        findViewById<Button>(R.id.btnView3D).setOnClickListener { ifc3dView.setViewPreset("3D") }
        findViewById<Button>(R.id.btnViewPlan).setOnClickListener { ifc3dView.setViewPreset("PLAN") }
        findViewById<Button>(R.id.btnViewFront).setOnClickListener { ifc3dView.setViewPreset("FRONT") }
        findViewById<Button>(R.id.btnViewSide).setOnClickListener { ifc3dView.setViewPreset("SIDE") }
        findViewById<Button>(R.id.btnToggleClip).setOnClickListener {
            val show = ifcClipBar.visibility != View.VISIBLE
            ifcClipBar.visibility = if (show) View.VISIBLE else View.GONE
            if (!show) {
                seekClipZ.progress = 100
                ifc3dView.clearClipPlane()
                tvClipLabel.text = "Tümü"
            }
        }
        btnClipAxis.setOnClickListener {
            currentClipAxis = (currentClipAxis + 1) % 3
            val axisName = when (currentClipAxis) { 1 -> "X"; 2 -> "Y"; else -> "Z" }
            btnClipAxis.text = "$axisName ▾"
            applyClipSlider(seekClipZ.progress)
        }
        seekClipZ.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                applyClipSlider(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        btnIfcShowAll.setOnClickListener {
            ifc3dView.showAllElements()
            btnIfcShowAll.visibility = View.GONE
        }
        ifc3dView.onElementPicked = { grp ->
            runOnUiThread { showSelectedIfcElement(grp) }
        }
        ifc3dView.onMeasureHudChanged = { info, showControls ->
            runOnUiThread {
                if (info == null) {
                    hudContainer.visibility = View.GONE
                } else {
                    tvMeasureInfo.text = info
                    btnHudUndo.visibility = if (showControls) View.VISIBLE else View.GONE
                    btnHudClear.visibility = if (showControls) View.VISIBLE else View.GONE
                    hudContainer.visibility = View.VISIBLE
                }
            }
        }
        findViewById<Button>(R.id.btnIfcHide).setOnClickListener {
            val grp = selectedIfcGroup ?: return@setOnClickListener
            ifc3dView.hideElement(grp.id)
            selectedIfcGroup = null
            ifcInfoBar.visibility = View.GONE
            btnIfcShowAll.visibility = View.VISIBLE
        }
        findViewById<Button>(R.id.btnIfcIsolate).setOnClickListener {
            val grp = selectedIfcGroup ?: return@setOnClickListener
            ifc3dView.isolateElement(grp.id)
            btnIfcShowAll.visibility = if (ifc3dView.hasHiddenOrIsolated()) View.VISIBLE else View.GONE
        }
        findViewById<Button>(R.id.btnIfcProps).setOnClickListener {
            selectedIfcGroup?.let { showIfcElementDetailsDialog(it) }
        }
        findViewById<Button>(R.id.btnIfcInfoClose).setOnClickListener {
            selectedIfcGroup = null
            ifcInfoBar.visibility = View.GONE
            ifc3dView.clearSelection()
        }

        tvStatus.text = DwgBridge.getEngineVersionLabel()

        cadCanvas.onHudChanged = { info, showControls ->
            if (info == null) {
                hudContainer.visibility = View.GONE
            } else {
                tvMeasureInfo.text = info
                btnHudUndo.visibility = if (showControls) View.VISIBLE else View.GONE
                btnHudClear.visibility = if (showControls) View.VISIBLE else View.GONE
                hudContainer.visibility = View.VISIBLE
            }
        }

        btnHudUndo.setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) ifc3dView.undoMeasurementPoint() else cadCanvas.undoLastPoint()
        }
        btnHudClear.setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) {
                ifc3dView.measureMode = false
                btnMeasure.text = getString(R.string.btn_measure)
            } else {
                cadCanvas.clearTools()
            }
        }

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            openSingleLauncher.launch(arrayOf("*/*"))
        }

        findViewById<Button>(R.id.btnRecent).setOnClickListener {
            showRecentFilesDialog()
        }

        findViewById<Button>(R.id.btnSnapshot).setOnClickListener {
            showSnapshotExportDialog()
        }

        tvEmptyHint.setOnClickListener {
            if (loadRecentFiles().isNotEmpty()) showRecentFilesDialog()
            else openSingleLauncher.launch(arrayOf("*/*"))
        }

        cadCanvas.onCoordinatePicked = { x, y ->
            val coordStr = String.format(Locale.US, "X=%.3f, Y=%.3f", x, y)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Koordinat", coordStr))
            Toast.makeText(this, "Panoya kopyalandı: $coordStr", Toast.LENGTH_SHORT).show()
        }

        cadCanvas.onEntityInspected = { ent ->
            val doc = cadCanvas.document
            if (ent == null || doc == null) {
                inspectedLayerName = null
                cadInspectCard.visibility = View.GONE
            } else {
                val layer = doc.layers[ent.layer]
                inspectedLayerName = ent.layer
                val typeLabel = when (ent) {
                    is DxfEntity.Line -> "Çizgi"
                    is DxfEntity.Polyline -> if (ent.closed) "Kapalı Çoklu Çizgi (${ent.pointCount} köşe)" else "Çoklu Çizgi (${ent.pointCount} köşe)"
                    is DxfEntity.Circle -> "Çember"
                    is DxfEntity.Arc -> "Yay"
                    is DxfEntity.Text -> "Yazı: ${ent.text}"
                    is DxfEntity.Point -> if (ent.name.isNotEmpty()) "Nokta (${ent.name})" else "Nokta"
                }
                val cnt = layer?.entityCount ?: 0
                tvCadInspectLayer.text = "Tabaka: ${ent.layer}"
                tvCadInspectDetail.text = "$typeLabel • Bu tabakada $cnt nesne var"
                cadInspectCard.visibility = View.VISIBLE
            }
        }

        findViewById<Button>(R.id.btnCadHideLayer).setOnClickListener {
            val doc = cadCanvas.document ?: return@setOnClickListener
            val lName = inspectedLayerName ?: return@setOnClickListener
            doc.layers[lName]?.visible = false
            cadCanvas.clearInspection()
            cadCanvas.notifyLayersChanged()
            cadInspectCard.visibility = View.GONE
            Toast.makeText(this, "$lName tabakası kapatıldı", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnCadIsolateLayer).setOnClickListener {
            val doc = cadCanvas.document ?: return@setOnClickListener
            val lName = inspectedLayerName ?: return@setOnClickListener
            for ((k, v) in doc.layers) {
                v.visible = (k == lName)
            }
            cadCanvas.notifyLayersChanged()
            Toast.makeText(this, "Yalnız '$lName' açık (diğerleri kapatıldı)", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnCadInspectClose).setOnClickListener {
            cadCanvas.clearInspection()
            cadInspectCard.visibility = View.GONE
        }

        btnInspect.setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) {
                Toast.makeText(this, "3D'de doğrudan elemana dokunarak seçebilirsiniz", Toast.LENGTH_SHORT).show()
            } else {
                val next = if (cadCanvas.toolMode == ToolMode.INSPECT) ToolMode.NONE else ToolMode.INSPECT
                setActiveTool(next)
            }
        }

        btnPointNames.setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) {
                Toast.makeText(this, "Nokta adları 2D DWG/DXF/NCZ çizimler içindir", Toast.LENGTH_SHORT).show()
            } else {
                val next = !cadCanvas.showPointNames
                cadCanvas.showPointNames = next
                btnPointNames.text = if (next) "Nokta Adı ✓" else "Nokta Adı"
            }
        }

        findViewById<Button>(R.id.btnBatch).setOnClickListener {
            chooseDxfVersionThen {
                openBatchFilesLauncher.launch(arrayOf("*/*"))
            }
        }

        findViewById<Button>(R.id.btnExportDxf).setOnClickListener {
            exportCurrentAsDxf()
        }

        findViewById<Button>(R.id.btnShareDxf).setOnClickListener {
            shareCurrentDxf()
        }

        findViewById<Button>(R.id.btnSearch).setOnClickListener {
            showTextSearchDialog()
        }

        findViewById<Button>(R.id.btnLayers).setOnClickListener {
            showLayersDialog()
        }

        btnMeasure.setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE && ifc3dView.document != null) {
                val next3d = !ifc3dView.measureMode
                ifc3dView.measureMode = next3d
                btnMeasure.text = if (next3d) "3D Ölçüm ✓" else getString(R.string.btn_measure)
            } else {
                val next = if (cadCanvas.toolMode == ToolMode.DISTANCE) ToolMode.NONE else ToolMode.DISTANCE
                setActiveTool(next)
            }
        }

        btnArea.setOnClickListener {
            val next = if (cadCanvas.toolMode == ToolMode.AREA) ToolMode.NONE else ToolMode.AREA
            setActiveTool(next)
        }

        btnCoord.setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) {
                Toast.makeText(this, "Koordinat aracı 2D DWG/DXF/NCZ içindir", Toast.LENGTH_SHORT).show()
            } else {
                val next = if (cadCanvas.toolMode == ToolMode.COORD) ToolMode.NONE else ToolMode.COORD
                setActiveTool(next)
            }
        }

        findViewById<Button>(R.id.btnFit).setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) ifc3dView.fitToModel() else cadCanvas.fitToScreen()
        }

        findViewById<Button>(R.id.btnRotateLeft).setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) ifc3dView.rotateYawBy(-90f) else cadCanvas.rotateBy(-90.0)
        }

        findViewById<Button>(R.id.btnRotateRight).setOnClickListener {
            if (ifc3dView.visibility == View.VISIBLE) ifc3dView.rotateYawBy(90f) else cadCanvas.rotateBy(90.0)
        }

        findViewById<Button>(R.id.btnTheme).setOnClickListener {
            val nextDark = !cadCanvas.darkBackground
            cadCanvas.darkBackground = nextDark
            ifc3dView.darkBackground = nextDark
        }

        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            handleIncomingUri(intent.data!!)
        }
    }

    private fun setActiveTool(mode: ToolMode) {
        cadCanvas.toolMode = mode
        btnMeasure.text = if (mode == ToolMode.DISTANCE) "Mesafe ✓" else getString(R.string.btn_measure)
        btnArea.text = if (mode == ToolMode.AREA) "Alan ✓" else getString(R.string.btn_area)
        btnCoord.text = if (mode == ToolMode.COORD) "Koordinat ✓" else "Koordinat"
        btnInspect.text = if (mode == ToolMode.INSPECT) "Sorgula ✓" else "Sorgula"
        if (mode != ToolMode.INSPECT) {
            cadInspectCard.visibility = View.GONE
        }
    }

    private fun showTextSearchDialog() {
        val ifcDoc = ifc3dView.document
        if (ifc3dView.visibility == View.VISIBLE && ifcDoc != null) {
            val input = EditText(this).apply {
                hint = "Kat, kolon, kiriş veya eleman adı..."
                setText(lastSearchQuery)
                setSelection(text.length)
                setPadding(48, 32, 48, 24)
            }
            AlertDialog.Builder(this)
                .setTitle("3D IFC Eleman Ara")
                .setView(input)
                .setPositiveButton("Ara") { _, _ ->
                    val q = input.text.toString().trim()
                    if (q.isNotEmpty()) {
                        lastSearchQuery = q
                        val ql = q.lowercase(trLocale)
                        val found = ifcDoc.groups.filter {
                            it.name.lowercase(trLocale).contains(ql) ||
                                it.categoryLabel.lowercase(trLocale).contains(ql) ||
                                it.storey.lowercase(trLocale).contains(ql)
                        }.distinctBy { "${it.name}|${it.storey}" }
                        if (found.isEmpty()) {
                            Toast.makeText(this, "\"$q\" bulunamadı", Toast.LENGTH_SHORT).show()
                        } else {
                            val shown = found.take(60)
                            val items = shown.map { "${it.name}  [${it.categoryLabel} • ${it.storey}]" }.toTypedArray()
                            AlertDialog.Builder(this)
                                .setTitle("\"$q\" — ${found.size} eleman")
                                .setItems(items) { _, which ->
                                    val chosen = shown[which]
                                    ifcDoc.categories[chosen.type]?.visible = true
                                    ifcDoc.storeys[chosen.storey]?.visible = true
                                    ifc3dView.focusOnGroup(chosen)
                                    showSelectedIfcElement(chosen)
                                }
                                .setPositiveButton("Kapat", null)
                                .show()
                        }
                    }
                }
                .setNegativeButton("İptal", null)
                .show()
            return
        }
        val doc = cadCanvas.document
        if (doc == null) {
            Toast.makeText(this, "Önce bir çizim açın", Toast.LENGTH_SHORT).show()
            return
        }

        val input = EditText(this).apply {
            hint = "Ada, parsel no veya metin yazın..."
            setText(lastSearchQuery)
            setSelection(text.length)
            setPadding(48, 32, 48, 24)
        }

        AlertDialog.Builder(this)
            .setTitle("Çizimde Metin Ara")
            .setView(input)
            .setPositiveButton("Ara") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotEmpty()) {
                    lastSearchQuery = query
                    performTextSearch(doc, query)
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun performTextSearch(doc: DxfDocument, query: String) {
        val qLower = query.lowercase(trLocale)
        val matches = doc.entities
            .filterIsInstance<DxfEntity.Text>()
            .filter { it.text.lowercase(trLocale).contains(qLower) }

        if (matches.isEmpty()) {
            Toast.makeText(this, "\"$query\" bulunamadı", Toast.LENGTH_SHORT).show()
            return
        }

        if (matches.size == 1) {
            val m = matches[0]
            doc.layers[m.layer]?.visible = true
            cadCanvas.notifyLayersChanged()
            cadCanvas.focusOnWorldPoint(m.x, m.y, m.text, m.height)
            return
        }

        val items = matches.map { "${it.text}   [${it.layer}]" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("\"$query\" — ${matches.size} sonuç")
            .setItems(items) { _, which ->
                val chosen = matches[which]
                doc.layers[chosen.layer]?.visible = true
                cadCanvas.notifyLayersChanged()
                cadCanvas.focusOnWorldPoint(chosen.x, chosen.y, chosen.text, chosen.height)
            }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun cleanOldCache(cacheDir: File) {
        try {
            cacheDir.listFiles()?.forEach { it.delete() }
        } catch (_: Throwable) {
        }
    }

    private fun handleIncomingUri(uri: Uri) {
        var displayName = getDisplayName(uri) ?: "cizim"
        var lower = displayName.lowercase(Locale.ROOT)
        if (!lower.endsWith(".dwg") && !lower.endsWith(".dxf") && !lower.endsWith(".ncz") && !lower.endsWith(".ifc")) {
            val sniffedExt = sniffFormatFromUri(uri)
            if (sniffedExt != null) {
                displayName = "$displayName.$sniffedExt"
                lower = displayName.lowercase(Locale.ROOT)
            } else {
                val ext = displayName.substringAfterLast('.', "")
                Toast.makeText(
                    this,
                    "Sadece .dwg, .dxf, .ncz veya .ifc açılabilir (seçilen: .$ext)",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
        }

        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
        }
        saveRecentFile(displayName, uri.toString())
        currentBaseName = displayName.substringBeforeLast('.', displayName)
        tvFileName.text = displayName

        lifecycleScope.launch {
            // Release previous drawing from RAM before loading a large new file
            cadCanvas.document = null
            ifc3dView.document = null
            if (ifc3dView.visibility == View.VISIBLE) runCatching { ifc3dView.onPause() }
            ifc3dView.visibility = View.GONE
            ifcHudBar.visibility = View.GONE
            ifcClipBar.visibility = View.GONE
            ifcInfoBar.visibility = View.GONE
            selectedIfcGroup = null
            cadCanvas.visibility = View.VISIBLE
            System.gc()

            showLoading("Dosya hazırlanıyor...")
            val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
            withContext(Dispatchers.IO) { cleanOldCache(cacheDir) }

            val ext = when { lower.endsWith(".dxf") -> "dxf"; lower.endsWith(".ncz") -> "ncz"; lower.endsWith(".ifc") -> "ifc"; else -> "dwg" }
            val inputFile = File(cacheDir, "in_current.$ext")

            val copied = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(inputFile).use { output -> input.copyTo(output, 65536) }
                    }
                    inputFile.exists() && inputFile.length() > 0
                } catch (_: Throwable) {
                    false
                }
            }

            if (!copied) {
                hideLoading()
                Toast.makeText(this@MainActivity, "Dosya okunamadı", Toast.LENGTH_LONG).show()
                return@launch
            }

            if (lower.endsWith(".ifc")) {
                currentSourceDwgFile = null
                currentDxfFile = null
                val sizeMb = inputFile.length() / (1024.0 * 1024.0)
                showLoading(String.format("3D IFC modeli okunuyor (%.2f MB)...", sizeMb))
                val ifcOutcome = withContext(Dispatchers.IO) {
                    try {
                        Pair(IfcParser.parse(inputFile), null as String?)
                    } catch (_: OutOfMemoryError) {
                        System.gc()
                        Pair(null, "IFC dosyası telefon belleği için çok büyük")
                    } catch (t: Throwable) {
                        Pair(null, "IFC okunamadı: ${t.message ?: "Bilinmeyen hata"}")
                    }
                }
                hideLoading()
                val ifcDoc = ifcOutcome.first
                if (ifcDoc == null || ifcDoc.groups.isEmpty()) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("IFC Açılamadı (v2.2.0)")
                        .setMessage("Dosya: $displayName\nAyrıntı: ${ifcOutcome.second ?: "3D geometri bulunamadı"}")
                        .setPositiveButton("Tamam", null)
                        .show()
                    return@launch
                }
                setActiveTool(ToolMode.NONE)
                tvEmptyHint.visibility = View.GONE
                cadCanvas.visibility = View.GONE
                cadInspectCard.visibility = View.GONE
                ifc3dView.visibility = View.VISIBLE
                runCatching { ifc3dView.onResume() }
                ifcHudBar.visibility = View.VISIBLE
                ifcClipBar.visibility = View.GONE
                btnIfcShowAll.visibility = View.GONE
                currentClipAxis = 0
                btnClipAxis.text = "Z ▾"
                seekClipZ.progress = 100
                tvClipLabel.text = "Tümü"
                ifc3dView.measureMode = false
                btnMeasure.text = getString(R.string.btn_measure)
                ifc3dView.document = ifcDoc
                tvStatus.text = "v2.2.0 • 3D IFC (${ifcDoc.schema}) • ${ifcDoc.elementCount} eleman • ${ifcDoc.storeys.size} kat • ${ifcDoc.triangleCount} üçgen"
                return@launch
            }

            if (lower.endsWith(".ncz")) {
                currentSourceDwgFile = null
                currentDxfFile = null
                val sizeMb = inputFile.length() / (1024.0 * 1024.0)
                showLoading(String.format("NetCAD NCZ okunuyor (%.1f MB)...", sizeMb))
                val nczOutcome = withContext(Dispatchers.IO) {
                    try {
                        Pair(NczParser.parse(inputFile), null as String?)
                    } catch (_: OutOfMemoryError) {
                        System.gc()
                        Pair(null, "NCZ dosyası telefon belleği için çok büyük")
                    } catch (t: Throwable) {
                        Pair(null, "NCZ okunamadı: ${t.message ?: "Bilinmeyen hata"}")
                    }
                }
                hideLoading()
                val res = nczOutcome.first
                if (res == null) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("NCZ Açılamadı (v2.2.0)")
                        .setMessage("Dosya: $displayName\nAyrıntı: ${nczOutcome.second ?: "Bilinmeyen hata"}")
                        .setPositiveButton("Tamam", null)
                        .show()
                    return@launch
                }
                val doc = res.document
                setActiveTool(ToolMode.NONE)
                tvEmptyHint.visibility = View.GONE
                cadCanvas.document = doc
                val skipNote = if (res.skippedPoints > 0) " • ${res.skippedPoints} nokta süzüldü" else ""
                val truncNote = if (doc.truncated) " • 500K sınır" else ""
                tvStatus.text = "v2.2.0 • NCZ (${res.versionName}) • ${doc.entities.size} nesne • ${doc.layers.size} katman$skipNote$truncNote"
                return@launch
            }

            val dxfToRender: File
            var statusPrefix = "DXF"

            if (lower.endsWith(".dxf")) {
                currentSourceDwgFile = null
                dxfToRender = inputFile
            } else {
                currentSourceDwgFile = inputFile
                val sizeMb = inputFile.length() / (1024.0 * 1024.0)
                showLoading(String.format("DWG → DXF dönüştürülüyor (%.1f MB)...", sizeMb))
                val outDxf = File(cacheDir, "out_current.dxf")
                var res = withContext(Dispatchers.IO) {
                    DwgBridge.convertInIsolatedProcess(this@MainActivity, inputFile.absolutePath, outDxf.absolutePath, 2000, 0)
                }
                if (!res.success && !res.crashedNative && (!outDxf.exists() || outDxf.length() < 128L)) {
                    showLoading("Güvenli doğrudan çıkarma deneniyor...")
                    res = withContext(Dispatchers.IO) {
                        DwgBridge.convertInIsolatedProcess(this@MainActivity, inputFile.absolutePath, outDxf.absolutePath, 2000, 1)
                    }
                }
                if (!res.success || !outDxf.exists() || outDxf.length() < 64L) {
                    hideLoading()
                    val detail = res.errorMessage ?: "Desteklenmeyen sürüm"
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("DWG Açılamadı (v2.2.0)")
                        .setMessage("Dosya: $displayName\nAyrıntı: $detail")
                        .setPositiveButton("Tamam", null)
                        .show()
                    return@launch
                }
                dxfToRender = outDxf
                statusPrefix = "DWG (${res.sourceVersion}) → DXF (${res.outputVersion})"
            }

            currentDxfFile = dxfToRender
            showLoading("Çizim belleğe yükleniyor...")
            var parseResult = withContext(Dispatchers.IO) {
                try {
                    Pair(DxfParser.parse(dxfToRender), null as String?)
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    Pair(null, "Dosya telefon belleği için çok büyük (DXF olarak kaydedebilirsiniz)")
                } catch (t: Throwable) {
                    Pair(null, "DXF ayrıştırılamadı: ${t.message ?: "Bilinmeyen hata"}")
                }
            }

            // If standard DXF yielded 0 entities on a DWG, automatically retry with direct C geometry extraction!
            if (currentSourceDwgFile != null && (parseResult.first == null || parseResult.first!!.entities.isEmpty())) {
                showLoading("0 nesne bulundu — doğrudan geometri çıkarılıyor...")
                val safeDxf = File(cacheDir, "out_safe.dxf")
                val safeRes = withContext(Dispatchers.IO) {
                    DwgBridge.convertInIsolatedProcess(
                        this@MainActivity,
                        currentSourceDwgFile!!.absolutePath,
                        safeDxf.absolutePath,
                        2000,
                        1
                    )
                }
                if (safeRes.success && safeDxf.exists() && safeDxf.length() > 64L) {
                    currentDxfFile = safeDxf
                    statusPrefix = "DWG (${safeRes.sourceVersion}) → ${safeRes.outputVersion}"
                    parseResult = withContext(Dispatchers.IO) {
                        try {
                            Pair(DxfParser.parse(safeDxf), null as String?)
                        } catch (t: Throwable) {
                            Pair(null, "DXF ayrıştırılamadı: ${t.message}")
                        }
                    }
                }
            }
            hideLoading()

            val doc = parseResult.first
            if (doc == null) {
                Toast.makeText(this@MainActivity, parseResult.second ?: "Çizim açılamadı", Toast.LENGTH_LONG).show()
                return@launch
            }

            setActiveTool(ToolMode.NONE)
            tvEmptyHint.visibility = View.GONE
            cadCanvas.document = doc
            val truncNote = if (doc.truncated) " (kısmi önizleme)" else ""
            tvStatus.text = "v2.2.0 • $statusPrefix • ${doc.entities.size} nesne • ${doc.layers.size} katman$truncNote"
            if (doc.entities.isEmpty()) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("0 Nesne Algılandı (v2.2.0)")
                    .setMessage("Dosya: $displayName\nDurum: $statusPrefix\nTanı: ${doc.debugSummary}")
                    .setPositiveButton("Tamam", null)
                    .show()
            }
            if (doc.truncated) {
                Toast.makeText(
                    this@MainActivity,
                    "Çok büyük çizim: bellek koruması için ilk ${doc.entities.size} nesne gösteriliyor (DXF kaydı tamdır).",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun exportCurrentAsDxf() {
        val dwgFile = currentSourceDwgFile
        val dxfFile = currentDxfFile
        val activeIfc = ifc3dView.document
        if ((dxfFile == null || !dxfFile.exists()) && ifc3dView.visibility == View.VISIBLE && activeIfc != null) {
            lifecycleScope.launch {
                showLoading("3D IFC → DXF hazırlanıyor...")
                val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
                val outDxf = File(cacheDir, "${currentBaseName.replace(Regex("[^A-Za-z0-9._-]"), "_")}_ifc.dxf")
                val ok = withContext(Dispatchers.IO) {
                    try {
                        IfcParser.writeDxf(activeIfc, outDxf)
                        outDxf.exists() && outDxf.length() > 64L
                    } catch (_: Throwable) { false }
                }
                hideLoading()
                if (ok) {
                    currentDxfFile = outDxf
                    saveDxfLauncher.launch("${currentBaseName}.dxf")
                } else {
                    Toast.makeText(this@MainActivity, "IFC → DXF dönüştürülemedi", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        val activeDoc = cadCanvas.document
        if ((dxfFile == null || !dxfFile.exists()) && activeDoc != null) {
            lifecycleScope.launch {
                showLoading("NCZ → DXF hazırlanıyor...")
                val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
                val outDxf = File(cacheDir, "${currentBaseName.replace(Regex("[^A-Za-z0-9._-]"), "_")}_ncz.dxf")
                val ok = withContext(Dispatchers.IO) {
                    try {
                        NczParser.writeDxf(activeDoc, outDxf)
                        outDxf.exists() && outDxf.length() > 64L
                    } catch (_: Throwable) {
                        false
                    }
                }
                hideLoading()
                if (ok) {
                    currentDxfFile = outDxf
                    saveDxfLauncher.launch("${currentBaseName}.dxf")
                } else {
                    Toast.makeText(this@MainActivity, "NCZ → DXF dönüştürülemedi", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if (dxfFile == null || !dxfFile.exists()) {
            Toast.makeText(this, "Önce bir DWG, DXF veya NCZ açın", Toast.LENGTH_SHORT).show()
            return
        }

        if (dwgFile != null && dwgFile.exists()) {
            chooseDxfVersionThen {
                lifecycleScope.launch {
                    showLoading("Seçilen DXF sürümüne çevriliyor...")
                    val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
                    val outDxf = File(cacheDir, "${currentBaseName.replace(Regex("[^A-Za-z0-9._-]"), "_")}_R${selectedTargetDxfVersion}.dxf")
                    val res = withContext(Dispatchers.IO) {
                        DwgBridge.convertInIsolatedProcess(this@MainActivity, dwgFile.absolutePath, outDxf.absolutePath, selectedTargetDxfVersion, 0)
                    }
                    hideLoading()
                    if (res.success && outDxf.exists()) {
                        currentDxfFile = outDxf
                        saveDxfLauncher.launch("${currentBaseName}.dxf")
                    } else {
                        Toast.makeText(this@MainActivity, "Dönüşüm hatası: ${res.errorMessage}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } else {
            saveDxfLauncher.launch("${currentBaseName}.dxf")
        }
    }

    override fun onResume() {
        super.onResume()
        if (ifc3dView.visibility == View.VISIBLE) {
            runCatching { ifc3dView.onResume() }
        }
    }

    override fun onPause() {
        if (ifc3dView.visibility == View.VISIBLE) {
            runCatching { ifc3dView.onPause() }
        }
        super.onPause()
    }

    private fun shareCurrentDxf() {
        val dxfFile = currentDxfFile
        val activeIfc = ifc3dView.document
        if ((dxfFile == null || !dxfFile.exists()) && ifc3dView.visibility == View.VISIBLE && activeIfc != null) {
            lifecycleScope.launch {
                showLoading("3D IFC → DXF paylaşım için hazırlanıyor...")
                val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
                val outDxf = File(cacheDir, "${currentBaseName.replace(Regex("[^A-Za-z0-9._-]"), "_")}_ifc.dxf")
                val ok = withContext(Dispatchers.IO) {
                    try {
                        IfcParser.writeDxf(activeIfc, outDxf)
                        outDxf.exists() && outDxf.length() > 64L
                    } catch (_: Throwable) {
                        false
                    }
                }
                hideLoading()
                if (ok) {
                    currentDxfFile = outDxf
                    shareCurrentDxf()
                } else {
                    Toast.makeText(this@MainActivity, "Paylaşım için DXF oluşturulamadı", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        val activeDoc = cadCanvas.document
        if ((dxfFile == null || !dxfFile.exists()) && activeDoc != null) {
            lifecycleScope.launch {
                showLoading("NCZ → DXF paylaşım için hazırlanıyor...")
                val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
                val outDxf = File(cacheDir, "${currentBaseName.replace(Regex("[^A-Za-z0-9._-]"), "_")}_ncz.dxf")
                val ok = withContext(Dispatchers.IO) {
                    try {
                        NczParser.writeDxf(activeDoc, outDxf)
                        outDxf.exists() && outDxf.length() > 64L
                    } catch (_: Throwable) {
                        false
                    }
                }
                hideLoading()
                if (ok) {
                    currentDxfFile = outDxf
                    shareCurrentDxf()
                } else {
                    Toast.makeText(this@MainActivity, "Paylaşım için DXF oluşturulamadı", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if (dxfFile == null || !dxfFile.exists()) {
            Toast.makeText(this, "Paylaşılacak DXF yok", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", dxfFile)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/dxf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "DXF Paylaş"))
    }

    private fun chooseDxfVersionThen(onChosen: () -> Unit) {
        val labels = arrayOf(
            "DXF R2000 (En Uyumlu — Önerilen)",
            "DXF R2004",
            "DXF R2010",
            "DXF R2013",
            "DXF R2018",
            "Orijinal DWG Sürümü"
        )
        val codes = intArrayOf(2000, 2004, 2010, 2013, 2018, 0)
        val checkedIdx = codes.indexOf(selectedTargetDxfVersion).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Hedef DXF Sürümü")
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                selectedTargetDxfVersion = codes[which]
                dialog.dismiss()
                onChosen()
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun runBatchConversion(uris: List<Uri>, treeUri: Uri) {
        val outDirDoc = DocumentFile.fromTreeUri(this, treeUri)
        if (outDirDoc == null || !outDirDoc.canWrite()) {
            Toast.makeText(this, "Seçilen klasöre yazılamıyor", Toast.LENGTH_LONG).show()
            return
        }

        lifecycleScope.launch {
            var okCount = 0
            var failCount = 0
            val cacheDir = File(cacheDir, "converted").apply { mkdirs() }

            for ((idx, uri) in uris.withIndex()) {
                val name = getDisplayName(uri) ?: "dosya_${idx + 1}.dwg"
                val base = name.substringBeforeLast('.', name)
                showLoading("Toplu Dönüşüm (${idx + 1}/${uris.size}): $name")

                val success = withContext(Dispatchers.IO) {
                    try {
                        val isNcz = name.lowercase(Locale.ROOT).endsWith(".ncz")
                        val tmpIn = File(cacheDir, if (isNcz) "batch_in_$idx.ncz" else "batch_in_$idx.dwg")
                        val tmpOut = File(cacheDir, "batch_out_$idx.dxf")
                        contentResolver.openInputStream(uri)?.use { inp ->
                            FileOutputStream(tmpIn).use { out -> inp.copyTo(out, 65536) }
                        }
                        val okConv = if (isNcz) {
                            val parsed = NczParser.parse(tmpIn)
                            NczParser.writeDxf(parsed.document, tmpOut)
                            tmpOut.exists() && tmpOut.length() > 64L
                        } else {
                            val res = DwgBridge.convertInIsolatedProcess(this@MainActivity, tmpIn.absolutePath, tmpOut.absolutePath, selectedTargetDxfVersion, 0)
                            res.success && tmpOut.exists()
                        }
                        if (!okConv) {
                            tmpIn.delete()
                            tmpOut.delete()
                            return@withContext false
                        }
                        val created = outDirDoc.createFile("application/dxf", "$base.dxf") ?: return@withContext false
                        contentResolver.openOutputStream(created.uri)?.use { out ->
                            FileInputStream(tmpOut).use { it.copyTo(out, 65536) }
                        }
                        tmpIn.delete()
                        tmpOut.delete()
                        true
                    } catch (_: Throwable) {
                        false
                    }
                }

                if (success) okCount++ else failCount++
            }

            hideLoading()
            Toast.makeText(
                this@MainActivity,
                "Tamamlandı: $okCount başarılı, $failCount hatalı",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showLayersDialog() {
        val ifcDoc = ifc3dView.document
        if (ifc3dView.visibility == View.VISIBLE && ifcDoc != null) {
            val allItems = ArrayList<IfcFilterItem>()
            allItems.addAll(ifcDoc.categories.values)
            allItems.addAll(ifcDoc.storeys.values)
            val catCount = ifcDoc.categories.size
            val labels = allItems.mapIndexed { idx, it ->
                val tag = if (idx < catCount) "Eleman" else "Kat"
                "[$tag] ${it.label} (${it.count})"
            }.toTypedArray()
            val checked = allItems.map { it.visible }.toBooleanArray()
            AlertDialog.Builder(this)
                .setTitle("3D IFC Kat & Eleman Filtresi")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    allItems[which].visible = isChecked
                    ifc3dView.refreshFilters()
                }
                .setNeutralButton("Tümünü Aç") { _, _ ->
                    allItems.forEach { it.visible = true }
                    ifc3dView.refreshFilters()
                }
                .setNegativeButton("Sadece Taşıyıcı") { _, _ ->
                    ifcDoc.storeys.values.forEach { it.visible = true }
                    val structTypes = setOf("IFCCOLUMN", "IFCBEAM", "IFCSLAB", "IFCFOOTING", "IFCPILE", "IFCMEMBER", "IFCPLATE")
                    ifcDoc.categories.values.forEach { it.visible = it.key in structTypes }
                    ifc3dView.refreshFilters()
                }
                .setPositiveButton("Kapat", null)
                .show()
            return
        }
        val doc = cadCanvas.document
        if (doc == null || doc.layers.isEmpty()) {
            Toast.makeText(this, "Açık çizim yok", Toast.LENGTH_SHORT).show()
            return
        }
        val layerList = doc.layers.values.sortedByDescending { it.entityCount }
        val filtered = ArrayList<DxfLayer>(layerList)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 8)
        }
        val searchBox = EditText(this).apply {
            hint = "Tabaka ara... (örn: ADA, YOL, HH_ESKİ)"
            setSingleLine(true)
        }
        val listView = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
        }
        val adapter = ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_multiple_choice,
            filtered.map { "${it.name} (${it.entityCount})" }.toMutableList()
        )
        listView.adapter = adapter

        fun syncChecks() {
            for (i in filtered.indices) {
                listView.setItemChecked(i, filtered[i].visible)
            }
        }
        syncChecks()

        listView.setOnItemClickListener { _, _, position, _ ->
            if (position in filtered.indices) {
                filtered[position].visible = listView.isItemChecked(position)
                cadCanvas.notifyLayersChanged()
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                filtered.clear()
                for (l in layerList) {
                    if (q.isEmpty() || l.name.lowercase(Locale.ROOT).contains(q)) {
                        filtered.add(l)
                    }
                }
                adapter.clear()
                adapter.addAll(filtered.map { "${it.name} (${it.entityCount})" })
                adapter.notifyDataSetChanged()
                syncChecks()
            }
        })

        container.addView(searchBox)
        container.addView(listView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.48f).toInt()
        ))

        AlertDialog.Builder(this)
            .setTitle("Katmanlar (${layerList.size})")
            .setView(container)
            .setNeutralButton("Tümünü Aç") { _, _ ->
                layerList.forEach { it.visible = true }
                cadCanvas.notifyLayersChanged()
            }
            .setNegativeButton("Tümünü Kapat") { _, _ ->
                layerList.forEach { it.visible = false }
                cadCanvas.notifyLayersChanged()
            }
            .setPositiveButton("Tamam", null)
            .show()
    }

    private fun getDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment
    }

    private fun showLoading(msg: String) {
        tvProgressText.text = msg
        progressOverlay.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        progressOverlay.visibility = View.GONE
    }

    private fun applyClipSlider(progress: Int) {
        val doc = ifc3dView.document ?: return
        val minV = when (currentClipAxis) { 1 -> doc.minX; 2 -> doc.minY; else -> doc.minZ }
        val maxV = when (currentClipAxis) { 1 -> doc.maxX; 2 -> doc.maxY; else -> doc.maxZ }
        val axisName = when (currentClipAxis) { 1 -> "X"; 2 -> "Y"; else -> "Z" }
        if (progress >= 100) {
            ifc3dView.clearClipPlane()
            tvClipLabel.text = "Tümü"
        } else {
            val v = minV + (maxV - minV) * (progress / 100f)
            ifc3dView.setClipPlane(currentClipAxis, v)
            tvClipLabel.text = String.format(Locale.US, "%s ≤ %.1fm", axisName, v)
        }
    }

    private fun showSelectedIfcElement(grp: IfcMeshGroup?) {
        selectedIfcGroup = grp
        if (grp == null) {
            ifcInfoBar.visibility = View.GONE
            return
        }
        tvIfcElemTitle.text = "${grp.name}  [${grp.categoryLabel}]"
        val dims = String.format(Locale.US, "%.2f×%.2f×%.2f m", grp.sizeX, grp.sizeY, grp.sizeZ)
        val matPart = if (grp.material.isNotBlank()) " • ${grp.material}" else ""
        tvIfcElemSub.text = "${grp.storey} • $dims$matPart"
        ifcInfoBar.visibility = View.VISIBLE
    }

    private fun showIfcElementDetailsDialog(grp: IfcMeshGroup) {
        val sb = StringBuilder()
        sb.append("Eleman: ").append(grp.name).append("\n")
        sb.append("Sınıf: ").append(grp.categoryLabel).append(" (").append(grp.type).append(")\n")
        sb.append("Kat: ").append(grp.storey).append("\n")
        if (grp.profileName.isNotBlank()) sb.append("Kesit / Profil: ").append(grp.profileName).append("\n")
        if (grp.material.isNotBlank()) sb.append("Malzeme: ").append(grp.material).append("\n")
        sb.append(String.format(Locale.US, "Boyutlar (X×Y×Z): %.2f × %.2f × %.2f m\n", grp.sizeX, grp.sizeY, grp.sizeZ))
        sb.append(String.format(Locale.US, "Kot (Z): %.2f m .. %.2f m\n", grp.minZ, grp.maxZ))
        if (grp.properties.isNotEmpty()) {
            sb.append("\nBIM Özellikleri (Pset / Metraj):\n")
            for ((k, v) in grp.properties) {
                sb.append("• ").append(k).append(": ").append(v).append("\n")
            }
        }
        AlertDialog.Builder(this)
            .setTitle("BIM Eleman Bilgisi")
            .setMessage(sb.toString().trim())
            .setPositiveButton("Kapat", null)
            .show()
    }

    private fun sniffFormatFromUri(uri: Uri): String? {
        return try {
            val buf = ByteArray(512)
            val n = contentResolver.openInputStream(uri)?.use { it.read(buf) } ?: 0
            if (n <= 4) return null
            val ascii = String(buf, 0, n, Charsets.ISO_8859_1)
            when {
                ascii.startsWith("AC10") -> "dwg"
                ascii.contains("ISO-10303-21") || ascii.contains("FILE_SCHEMA") -> "ifc"
                ascii.contains("SECTION") && (ascii.contains("HEADER") || ascii.contains("ENTITIES")) -> "dxf"
                ascii.contains("NCZ") || ascii.contains("NETCAD") -> "ncz"
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadRecentFiles(): List<Pair<String, String>> {
        val raw = getSharedPreferences("dwgcep_prefs", MODE_PRIVATE).getString("recent_files", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab > 0 && tab + 1 < line.length) Pair(line.substring(0, tab), line.substring(tab + 1)) else null
        }
    }

    private fun saveRecentFile(name: String, uriStr: String) {
        val cleanName = name.replace('\t', ' ').replace('\n', ' ')
        val list = ArrayList<Pair<String, String>>()
        list.add(Pair(cleanName, uriStr))
        for (item in loadRecentFiles()) {
            if (item.second != uriStr && list.size < 8) list.add(item)
        }
        val encoded = list.joinToString("\n") { "${it.first}\t${it.second}" }
        getSharedPreferences("dwgcep_prefs", MODE_PRIVATE).edit().putString("recent_files", encoded).apply()
    }

    private fun showRecentFilesDialog() {
        val recent = loadRecentFiles()
        if (recent.isEmpty()) {
            Toast.makeText(this, "Henüz açılmış dosya yok", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = recent.map { (nm, _) ->
            val ext = nm.substringAfterLast('.', "").uppercase(Locale.ROOT)
            "[$ext]  $nm"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Son Açılan Dosyalar")
            .setItems(labels) { _, which ->
                val targetUri = Uri.parse(recent[which].second)
                handleIncomingUri(targetUri)
            }
            .setNeutralButton("Temizle") { _, _ ->
                getSharedPreferences("dwgcep_prefs", MODE_PRIVATE).edit().remove("recent_files").apply()
                Toast.makeText(this, "Geçmiş temizlendi", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun showSnapshotExportDialog() {
        val has3d = ifc3dView.visibility == View.VISIBLE && ifc3dView.document != null
        val has2d = cadCanvas.visibility == View.VISIBLE && cadCanvas.document != null
        if (!has3d && !has2d) {
            Toast.makeText(this, "Önce bir çizim veya 3D IFC açın", Toast.LENGTH_SHORT).show()
            return
        }
        val options = arrayOf(
            "PNG Görüntü Paylaş (WhatsApp / Mail)",
            "PDF Pafta Paylaş (Başlıklı Çıktı)"
        )
        AlertDialog.Builder(this)
            .setTitle("Şantiye Çıktısı Al")
            .setItems(options) { _, which ->
                captureViewportAndShare(asPdf = (which == 1), is3d = has3d)
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun captureViewportAndShare(asPdf: Boolean, is3d: Boolean) {
        val targetView: View = if (is3d) ifc3dView else cadCanvas
        val w = targetView.width
        val h = targetView.height
        if (w <= 0 || h <= 0) {
            Toast.makeText(this, "Görüntü yakalanamadı", Toast.LENGTH_SHORT).show()
            return
        }
        showLoading(if (asPdf) "PDF pafta hazırlanıyor..." else "PNG görüntü hazırlanıyor...")
        val rawBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (is3d) {
            PixelCopy.request(
                ifc3dView,
                rawBmp,
                { copyResult ->
                    if (copyResult == PixelCopy.SUCCESS) {
                        finalizeAndShareSnapshot(rawBmp, asPdf)
                    } else {
                        rawBmp.recycle()
                        hideLoading()
                        Toast.makeText(this, "3D ekran görüntüsü alınamadı", Toast.LENGTH_SHORT).show()
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } else {
            val canvas = Canvas(rawBmp)
            cadCanvas.draw(canvas)
            finalizeAndShareSnapshot(rawBmp, asPdf)
        }
    }

    private fun finalizeAndShareSnapshot(rawBmp: Bitmap, asPdf: Boolean) {
        val fileNameText = tvFileName.text?.toString() ?: currentBaseName
        val statusText = tvStatus.text?.toString() ?: ""
        val hudText = if (hudContainer.visibility == View.VISIBLE) tvMeasureInfo.text?.toString() ?: "" else ""
        val elemText = if (ifcInfoBar.visibility == View.VISIBLE) {
            "${tvIfcElemTitle.text} — ${tvIfcElemSub.text}"
        } else ""
        val dateStr = SimpleDateFormat("dd.MM.yyyy HH:mm", trLocale).format(Date())

        lifecycleScope.launch {
            val outFile = withContext(Dispatchers.IO) {
                try {
                    val rawW = rawBmp.width
                    val rawH = rawBmp.height
                    val footerH = (rawH * 0.11f).toInt().coerceIn(96, 180)
                    val outBmp = Bitmap.createBitmap(rawW, rawH + footerH, Bitmap.Config.ARGB_8888)
                    val cv = Canvas(outBmp)
                    cv.drawBitmap(rawBmp, 0f, 0f, null)
                    rawBmp.recycle()

                    val bgPaint = Paint().apply { color = Color.parseColor("#161B22") }
                    cv.drawRect(0f, rawH.toFloat(), outBmp.width.toFloat(), outBmp.height.toFloat(), bgPaint)
                    val borderPaint = Paint().apply { color = Color.parseColor("#38BDF8"); strokeWidth = 3f }
                    cv.drawLine(0f, rawH.toFloat(), outBmp.width.toFloat(), rawH.toFloat(), borderPaint)

                    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        textSize = (footerH * 0.28f).coerceIn(22f, 38f)
                        isFakeBoldText = true
                    }
                    val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.parseColor("#CBD5E1")
                        textSize = (footerH * 0.21f).coerceIn(16f, 28f)
                    }
                    val pad = 24f
                    val y0 = rawH.toFloat()
                    cv.drawText(fileNameText, pad, y0 + footerH * 0.34f, titlePaint)
                    val line2 = listOf(hudText, elemText, statusText).firstOrNull { it.isNotBlank() } ?: "DwgCep"
                    cv.drawText(line2, pad, y0 + footerH * 0.64f, subPaint)
                    cv.drawText("DwgCep v2.2.0  •  $dateStr", pad, y0 + footerH * 0.89f, subPaint)

                    val cacheSub = File(cacheDir, "converted").apply { mkdirs() }
                    val safeBase = currentBaseName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val target = if (asPdf) File(cacheSub, "${safeBase}_pafta.pdf") else File(cacheSub, "${safeBase}_goruntu.png")

                    if (asPdf) {
                        val pdf = PdfDocument()
                        val pageW = 1240
                        val pageH = ((outBmp.height.toFloat() / outBmp.width.toFloat()) * pageW).toInt().coerceAtLeast(400)
                        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
                        val page = pdf.startPage(pageInfo)
                        page.canvas.drawBitmap(outBmp, null, Rect(0, 0, pageW, pageH), Paint(Paint.FILTER_BITMAP_FLAG))
                        pdf.finishPage(page)
                        FileOutputStream(target).use { pdf.writeTo(it) }
                        pdf.close()
                    } else {
                        FileOutputStream(target).use { outBmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    }
                    outBmp.recycle()
                    if (target.exists() && target.length() > 64L) target else null
                } catch (_: Throwable) {
                    null
                }
            }
            hideLoading()
            if (outFile == null) {
                Toast.makeText(this@MainActivity, "Çıktı oluşturulamadı", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val uri = FileProvider.getUriForFile(this@MainActivity, "${packageName}.fileprovider", outFile)
            val mime = if (asPdf) "application/pdf" else "image/png"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, if (asPdf) "PDF Pafta Paylaş" else "PNG Görüntü Paylaş"))
        }
    }
}
