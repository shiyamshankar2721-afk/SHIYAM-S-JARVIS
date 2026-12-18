package com.shiyam.jarvis

import android.os.Handler
import android.os.Looper

/** Tiny in-process bridge so the foreground service can show its state in the UI. */
object JarvisBus {
    fun interface Listener {
        fun onState(status: String, transcript: String, response: String)
    }

    const val STANDBY = "SYSTEM STANDBY"
    const val DEFAULT_TRANSCRIPT = "Tap ACTIVATE, then say ‘Jarvis’."
    const val DEFAULT_RESPONSE = "Your assistant is ready."

    private val main = Handler(Looper.getMainLooper())

    @Volatile var status: String = STANDBY
        private set
    @Volatile var transcript: String = DEFAULT_TRANSCRIPT
        private set
    @Volatile var response: String = DEFAULT_RESPONSE
        private set
    @Volatile var listener: Listener? = null
    @Volatile var activityVisible: Boolean = false

    fun update(status: String? = null, transcript: String? = null, response: String? = null) {
        if (status != null) this.status = status
        if (transcript != null) this.transcript = transcript
        if (response != null) this.response = response
        main.post { listener?.onState(this.status, this.transcript, this.response) }
    }
}
