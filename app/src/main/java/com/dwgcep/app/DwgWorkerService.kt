package com.dwgcep.app

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger

class DwgWorkerService : Service() {

    companion object {
        const val MSG_CONVERT = 1
        const val MSG_RESULT = 2
        const val KEY_INPUT = "input"
        const val KEY_OUTPUT = "output"
        const val KEY_VERSION = "version"
        const val KEY_MODE = "mode"
        const val KEY_RAW_RESULT = "raw_result"
    }

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == MSG_CONVERT) {
                val replyTo = msg.replyTo ?: return
                val data = msg.data
                val inputPath = data.getString(KEY_INPUT) ?: ""
                val outputPath = data.getString(KEY_OUTPUT) ?: ""
                val targetVersion = data.getInt(KEY_VERSION, 2000)
                val mode = data.getInt(KEY_MODE, 0)

                // Run on 8 MB stack thread inside the isolated :dwgworker process
                Thread(
                    null,
                    {
                        val raw = try {
                            DwgBridge.callNativeInWorker(inputPath, outputPath, targetVersion, mode)
                        } catch (t: Throwable) {
                            "ERR|-98|${t.message ?: "Motor bellek hatasi"}"
                        }
                        val reply = Message.obtain(null, MSG_RESULT).apply {
                            this.data = Bundle().apply {
                                putString(KEY_RAW_RESULT, raw)
                            }
                        }
                        runCatching { replyTo.send(reply) }
                    },
                    "DwgWorkerThread",
                    8L * 1024L * 1024L
                ).start()
            }
        }
    }

    private val messenger = Messenger(incomingHandler)

    override fun onBind(intent: Intent?): IBinder = messenger.binder
}
