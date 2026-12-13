package com.dwgcep.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class DwgConvertResult(
    val success: Boolean,
    val sourceVersion: String,
    val outputVersion: String,
    val objectCount: Long,
    val warningFlags: Int,
    val crashedNative: Boolean = false,
    val errorMessage: String? = null
)

object DwgBridge {
    private var libLoaded = false

    private fun ensureLoaded() {
        if (!libLoaded) {
            System.loadLibrary("dwgbridge")
            libLoaded = true
        }
    }

    private external fun nativeConvertDwgToDxf(
        inputPath: String,
        outputPath: String,
        targetVersion: Int,
        mode: Int
    ): String

    private external fun nativeGetEngineVersion(): String

    fun getEngineVersionLabel(): String = "LibreDWG 0.15 (izole arm64)"

    internal fun callNativeInWorker(
        inputPath: String,
        outputPath: String,
        targetVersion: Int,
        mode: Int
    ): String {
        ensureLoaded()
        return nativeConvertDwgToDxf(inputPath, outputPath, targetVersion, mode)
    }

    private fun parseRawResult(raw: String): DwgConvertResult {
        val parts = raw.trim().split("|")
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
                errorMessage = parts.getOrElse(2) { raw.ifBlank { "Donusum basarisiz" } }
            )
        }
    }

    /**
     * Runs native LibreDWG inside the isolated :dwgworker Android Service process.
     * If LibreDWG crashes natively (SIGSEGV/OOM) on a corrupt/exotic R2018 file,
     * ONLY :dwgworker dies; the main app stays 100% alive and gets crashedNative=true.
     */
    fun convertInIsolatedProcess(
        context: Context,
        inputPath: String,
        outputPath: String,
        targetVersion: Int = 2000,
        mode: Int = 0
    ): DwgConvertResult {
        val appCtx = context.applicationContext
        val replyThread = HandlerThread("DwgIpcReply").apply { start() }
        val resultRef = AtomicReference<DwgConvertResult?>(null)
        val latch = CountDownLatch(1)

        val replyMessenger = Messenger(object : Handler(replyThread.looper) {
            override fun handleMessage(msg: Message) {
                if (msg.what == DwgWorkerService.MSG_RESULT) {
                    val raw = msg.data.getString(DwgWorkerService.KEY_RAW_RESULT) ?: "ERR|-90|Bos yanit"
                    resultRef.set(parseRawResult(raw))
                    latch.countDown()
                }
            }
        })

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    val remote = Messenger(service)
                    val msg = Message.obtain(null, DwgWorkerService.MSG_CONVERT).apply {
                        replyTo = replyMessenger
                        data = Bundle().apply {
                            putString(DwgWorkerService.KEY_INPUT, inputPath)
                            putString(DwgWorkerService.KEY_OUTPUT, outputPath)
                            putInt(DwgWorkerService.KEY_VERSION, targetVersion)
                            putInt(DwgWorkerService.KEY_MODE, mode)
                        }
                    }
                    remote.send(msg)
                } catch (t: Throwable) {
                    resultRef.set(DwgConvertResult(false, "", "", 0L, 0, true, "Servis iletisim hatasi: ${t.message}"))
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                // :dwgworker crashed natively (SIGSEGV / OOM) — main app survives!
                if (resultRef.get() == null) {
                    resultRef.set(
                        DwgConvertResult(
                            success = false,
                            sourceVersion = "",
                            outputVersion = "",
                            objectCount = 0L,
                            warningFlags = 0,
                            crashedNative = true,
                            errorMessage = "Bu DWG sürümü LibreDWG motorunda yerel hata verdi (uygulama korundu)"
                        )
                    )
                    latch.countDown()
                }
            }
        }

        val intent = Intent(appCtx, DwgWorkerService::class.java)
        val bound = try {
            appCtx.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {
            false
        }

        if (!bound) {
            replyThread.quitSafely()
            return convertInProcessFallback(inputPath, outputPath, targetVersion, mode)
        }

        val completed = latch.await(25, TimeUnit.SECONDS)
        runCatching { appCtx.unbindService(conn) }
        replyThread.quitSafely()

        if (!completed) {
            // Some MIUI/EMUI ROMs freeze secondary :dwgworker processes; fall back safely in-process
            return convertInProcessFallback(inputPath, outputPath, targetVersion, mode)
        }
        return resultRef.get() ?: DwgConvertResult(false, "", "", 0L, 0, false, "Bilinmeyen hata")
    }

    private fun convertInProcessFallback(
        inputPath: String,
        outputPath: String,
        targetVersion: Int,
        mode: Int
    ): DwgConvertResult {
        val ref = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        Thread(
            null,
            {
                val raw = try {
                    callNativeInWorker(inputPath, outputPath, targetVersion, mode)
                } catch (t: Throwable) {
                    "ERR|-97|${t.message ?: "Yerel motor hatasi"}"
                }
                ref.set(raw)
                latch.countDown()
            },
            "DwgFallbackThread",
            8L * 1024L * 1024L
        ).start()
        latch.await(60, TimeUnit.SECONDS)
        return parseRawResult(ref.get() ?: "ERR|-96|Donusum zaman asimi")
    }
}
