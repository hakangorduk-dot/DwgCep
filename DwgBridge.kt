package com.dwgcep.app

data class DwgConvertResult(
    val success: Boolean,
    val sourceVersion: String,
    val outputVersion: String,
    val objectCount: Long,
    val warningFlags: Int,
    val errorMessage: String? = null
)

object DwgBridge {
    init {
        System.loadLibrary("dwgbridge")
    }

    private external fun nativeConvertDwgToDxf(
        inputPath: String,
        outputPath: String,
        targetVersion: Int
    ): String

    external fun nativeGetEngineVersion(): String

    /**
     * targetVersion: 0 = original, 2000 = R2000 (most compatible), 2004, 2010, 2013, 2018
     */
    fun convertDwgToDxf(
        inputPath: String,
        outputPath: String,
        targetVersion: Int = 2000
    ): DwgConvertResult {
        val raw = nativeConvertDwgToDxf(inputPath, outputPath, targetVersion)
        val parts = raw.split("|")
        return if (parts.isNotEmpty() && parts[0] == "OK") {
            DwgConvertResult(
                success = true,
                sourceVersion = parts.getOrElse(1) { "DWG" },
                outputVersion = parts.getOrElse(2) { "DXF" },
                objectCount = parts.getOrElse(3) { "0" }.toLongOrNull() ?: 0L,
                warningFlags = parts.getOrElse(4) { "0" }.toIntOrNull() ?: 0
            )
        } else {
            DwgConvertResult(
                success = false,
                sourceVersion = "",
                outputVersion = "",
                objectCount = 0L,
                warningFlags = 0,
                errorMessage = parts.getOrElse(2) { raw }
            )
        }
    }
}
