package com.dwgcep.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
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

class MainActivity : AppCompatActivity() {

    private lateinit var cadCanvas: CadCanvasView
    private lateinit var tvFileName: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvEmptyHint: TextView
    private lateinit var tvMeasureInfo: TextView
    private lateinit var progressOverlay: LinearLayout
    private lateinit var tvProgressText: TextView
    private lateinit var btnMeasure: Button

    private var currentDxfFile: File? = null
    private var currentSourceDwgFile: File? = null
    private var currentBaseName: String = "cizim"
    private var pendingBatchUris: List<Uri> = emptyList()
    private var selectedTargetDxfVersion: Int = 2000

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
                    runCatching {
                        contentResolver.openOutputStream(destUri)?.use { out ->
                            FileInputStream(src).use { it.copyTo(out) }
                        }
                        true
                    }.getOrDefault(false)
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
        tvFileName = findViewById(R.id.tvFileName)
        tvStatus = findViewById(R.id.tvStatus)
        tvEmptyHint = findViewById(R.id.tvEmptyHint)
        tvMeasureInfo = findViewById(R.id.tvMeasureInfo)
        progressOverlay = findViewById(R.id.progressOverlay)
        tvProgressText = findViewById(R.id.tvProgressText)
        btnMeasure = findViewById(R.id.btnMeasure)

        tvStatus.text = runCatching { DwgBridge.nativeGetEngineVersion() }.getOrDefault("Çevrimdışı CAD")

        cadCanvas.onMeasureChanged = { info ->
            if (info == null) {
                tvMeasureInfo.visibility = View.GONE
            } else {
                tvMeasureInfo.text = info
                tvMeasureInfo.visibility = View.VISIBLE
            }
        }

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            openSingleLauncher.launch(arrayOf("*/*"))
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

        findViewById<Button>(R.id.btnLayers).setOnClickListener {
            showLayersDialog()
        }

        btnMeasure.setOnClickListener {
            cadCanvas.measureMode = !cadCanvas.measureMode
            btnMeasure.text = if (cadCanvas.measureMode) "Ölçüm ✓" else getString(R.string.btn_measure)
            if (cadCanvas.measureMode) {
                tvMeasureInfo.text = "Ölçüm açık — 2 noktaya dokunun (köşeye yakalar)"
                tvMeasureInfo.visibility = View.VISIBLE
            }
        }

        findViewById<Button>(R.id.btnFit).setOnClickListener {
            cadCanvas.fitToScreen()
        }

        findViewById<Button>(R.id.btnRotateLeft).setOnClickListener {
            cadCanvas.rotateBy(-90.0)
        }

        findViewById<Button>(R.id.btnRotateRight).setOnClickListener {
            cadCanvas.rotateBy(90.0)
        }

        findViewById<Button>(R.id.btnTheme).setOnClickListener {
            cadCanvas.darkBackground = !cadCanvas.darkBackground
        }

        // Handle "Open With" intent from WhatsApp / Files / Drive
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            handleIncomingUri(intent.data!!)
        }
    }

    private fun handleIncomingUri(uri: Uri) {
        val displayName = getDisplayName(uri) ?: "cizim.dwg"
        val lower = displayName.lowercase()
        currentBaseName = displayName.substringBeforeLast('.', displayName)
        tvFileName.text = displayName

        lifecycleScope.launch {
            showLoading("Dosya kopyalanıyor...")
            val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
            val inputFile = File(cacheDir, "input_${System.currentTimeMillis()}_${displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")}")

            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(inputFile).use { output -> input.copyTo(output) }
                    }
                    inputFile.exists() && inputFile.length() > 0
                }.getOrDefault(false)
            }

            if (!copied) {
                hideLoading()
                Toast.makeText(this@MainActivity, "Dosya okunamadı", Toast.LENGTH_LONG).show()
                return@launch
            }

            val dxfToRender: File
            var statusPrefix = "DXF"

            if (lower.endsWith(".dxf")) {
                currentSourceDwgFile = null
                dxfToRender = inputFile
            } else {
                currentSourceDwgFile = inputFile
                showLoading("DWG → DXF dönüştürülüyor (çevrimdışı)...")
                val outDxf = File(cacheDir, "${currentBaseName}.dxf")
                val res = withContext(Dispatchers.IO) {
                    DwgBridge.convertDwgToDxf(inputFile.absolutePath, outDxf.absolutePath, selectedTargetDxfVersion)
                }
                if (!res.success || !outDxf.exists() || outDxf.length() == 0L) {
                    hideLoading()
                    Toast.makeText(
                        this@MainActivity,
                        "DWG dönüştürülemedi: ${res.errorMessage ?: "Desteklenmeyen sürüm"}",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                dxfToRender = outDxf
                statusPrefix = "DWG (${res.sourceVersion}) → DXF (${res.outputVersion})"
            }

            currentDxfFile = dxfToRender
            showLoading("Çizim hazırlanıyor...")
            val doc = withContext(Dispatchers.IO) {
                runCatching { DxfParser.parse(dxfToRender) }.getOrNull()
            }
            hideLoading()

            if (doc == null) {
                Toast.makeText(this@MainActivity, "DXF ayrıştırılamadı", Toast.LENGTH_LONG).show()
                return@launch
            }

            tvEmptyHint.visibility = View.GONE
            cadCanvas.document = doc
            tvStatus.text = "$statusPrefix • ${doc.entities.size} nesne • ${doc.layers.size} katman"
        }
    }

    private fun exportCurrentAsDxf() {
        val dwgFile = currentSourceDwgFile
        val dxfFile = currentDxfFile
        if (dxfFile == null || !dxfFile.exists()) {
            Toast.makeText(this, "Önce bir DWG veya DXF açın", Toast.LENGTH_SHORT).show()
            return
        }

        if (dwgFile != null && dwgFile.exists()) {
            chooseDxfVersionThen {
                lifecycleScope.launch {
                    showLoading("Seçilen DXF sürümüne çevriliyor...")
                    val cacheDir = File(cacheDir, "converted").apply { mkdirs() }
                    val outDxf = File(cacheDir, "${currentBaseName}_R${selectedTargetDxfVersion}.dxf")
                    val res = withContext(Dispatchers.IO) {
                        DwgBridge.convertDwgToDxf(dwgFile.absolutePath, outDxf.absolutePath, selectedTargetDxfVersion)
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

    private fun shareCurrentDxf() {
        val dxfFile = currentDxfFile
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
                    runCatching {
                        val tmpIn = File(cacheDir, "batch_in_$idx.dwg")
                        val tmpOut = File(cacheDir, "batch_out_$idx.dxf")
                        contentResolver.openInputStream(uri)?.use { inp ->
                            FileOutputStream(tmpIn).use { out -> inp.copyTo(out) }
                        }
                        val res = DwgBridge.convertDwgToDxf(tmpIn.absolutePath, tmpOut.absolutePath, selectedTargetDxfVersion)
                        if (!res.success || !tmpOut.exists()) return@runCatching false

                        val created = outDirDoc.createFile("application/dxf", "$base.dxf") ?: return@runCatching false
                        contentResolver.openOutputStream(created.uri)?.use { out ->
                            FileInputStream(tmpOut).use { it.copyTo(out) }
                        }
                        tmpIn.delete()
                        tmpOut.delete()
                        true
                    }.getOrDefault(false)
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
        val doc = cadCanvas.document
        if (doc == null || doc.layers.isEmpty()) {
            Toast.makeText(this, "Açık çizim yok", Toast.LENGTH_SHORT).show()
            return
        }
        val layerList = doc.layers.values.toList()
        val names = layerList.map { "${it.name} (${it.entityCount})" }.toTypedArray()
        val checked = layerList.map { it.visible }.toBooleanArray()

        AlertDialog.Builder(this)
            .setTitle("Katmanlar (${layerList.size})")
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                layerList[which].visible = isChecked
                cadCanvas.invalidate()
            }
            .setNeutralButton("Tümünü Aç") { _, _ ->
                layerList.forEach { it.visible = true }
                cadCanvas.invalidate()
            }
            .setNegativeButton("Tümünü Kapat") { _, _ ->
                layerList.forEach { it.visible = false }
                cadCanvas.invalidate()
            }
            .setPositiveButton("Kapat", null)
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
}
