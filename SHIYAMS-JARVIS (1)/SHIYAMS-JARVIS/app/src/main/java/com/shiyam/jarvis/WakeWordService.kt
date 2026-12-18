package com.shiyam.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class WakeWordService : Service(), TextToSpeech.OnInitListener {
    @Volatile private var voskModel: Model? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var wakeThread: Thread? = null
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var commands: PhoneCommandHandler

    @Volatile private var listeningForWake = false
    @Volatile private var listeningForCommand = false
    @Volatile private var shuttingDown = false
    private val preparingModel = AtomicBoolean(false)

    // Text-to-speech state (main thread only, except the utterance callbacks map).
    private var ttsReady = false
    private var ttsFailed = false
    private val pendingSpeech = ArrayList<Pair<String, (() -> Unit)?>>()
    private val utteranceCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private var commandWatchdog: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        commands = PhoneCommandHandler(this)
        createNotificationChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (voskModel == null) prepareVoskModel() else startWakeListening()
        return START_STICKY
    }

    // ---------------------------------------------------------------------------------------------
    // Offline wake-word model (Vosk small English model, downloaded once)
    // ---------------------------------------------------------------------------------------------

    private fun prepareVoskModel() {
        if (!preparingModel.compareAndSet(false, true)) return
        setStatus("PREPARING VOICE MODEL", "Preparing offline voice model (first run needs internet)")
        thread(name = "jarvis-model-setup") {
            try {
                val modelDir = File(filesDir, MODEL_DIR_NAME)
                if (!File(modelDir, "conf/model.conf").exists()) {
                    val archive = File(cacheDir, MODEL_ZIP_NAME)
                    downloadModel(archive)
                    setStatus("UNPACKING VOICE MODEL", "Unpacking voice model")
                    extractModel(archive, filesDir)
                    archive.delete()
                }
                var actualDir = File(filesDir, MODEL_DIR_NAME)
                if (!File(actualDir, "conf/model.conf").exists()) {
                    // Fall back to whichever versioned folder the archive produced.
                    val candidate = filesDir.listFiles()?.firstOrNull {
                        it.isDirectory && it.name.startsWith("vosk-model-small-en-us") &&
                            File(it, "conf/model.conf").exists()
                    } ?: throw IllegalStateException("Downloaded Vosk model folder is missing")
                    actualDir = candidate
                }
                val model = Model(actualDir.absolutePath)
                if (shuttingDown) {
                    model.close()
                    return@thread
                }
                voskModel = model
                main.post { startWakeListening() }
            } catch (e: Exception) {
                // Remove a possibly broken download so the next attempt starts clean.
                File(cacheDir, MODEL_ZIP_NAME).delete()
                File(filesDir, MODEL_DIR_NAME).takeIf { !File(it, "conf/model.conf").exists() }?.deleteRecursively()
                if (!shuttingDown) {
                    setStatus("VOICE MODEL SETUP FAILED", "Voice model setup failed • press ACTIVATE to retry")
                    main.post {
                        speak("I could not prepare my offline voice model. Please check your internet connection and activate me again.")
                    }
                }
            } finally {
                preparingModel.set(false)
            }
        }
    }

    private fun downloadModel(destination: File) {
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Model download returned ${connection.responseCode}")
            }
            val total = connection.contentLengthLong
            var done = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent / 10 != lastPercent / 10) {
                                lastPercent = percent
                                setStatus("DOWNLOADING VOICE MODEL $percent%", "Downloading offline voice model: $percent%")
                            }
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun extractModel(zipFile: File, destination: File) {
        val root = destination.canonicalPath + File.separator
        java.util.zip.ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val output = File(destination, entry.name.replace('\\', '/'))
                if (!output.canonicalPath.startsWith(root)) throw SecurityException("Unsafe model archive path")
                if (entry.isDirectory) {
                    output.mkdirs()
                } else {
                    output.parentFile?.mkdirs()
                    FileOutputStream(output).use { out -> zip.copyTo(out) }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Wake word ("Jarvis") detection
    // ---------------------------------------------------------------------------------------------

    private fun startWakeListening() {
        if (shuttingDown || listeningForWake || listeningForCommand) return
        val model = voskModel ?: return
        listeningForWake = true
        setStatus("LISTENING FOR ‘JARVIS’", "Listening for ‘Jarvis’ • offline wake-word")
        wakeThread = thread(name = "jarvis-vosk-listener") {
            var voskRecognizer: Recognizer? = null
            var recorder: AudioRecord? = null
            var detected = false
            var failed = false
            try {
                voskRecognizer = Recognizer(model, SAMPLE_RATE.toFloat())
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) throw IllegalStateException("Audio recorder is unavailable")
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer * 2, 8192)
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Microphone could not be opened")
                }
                audioRecord = recorder
                recorder.startRecording()
                val buffer = ByteArray(4096)
                while (listeningForWake && !shuttingDown) {
                    val count = recorder.read(buffer, 0, buffer.size)
                    if (count < 0) throw IllegalStateException("Audio read error $count")
                    if (count == 0) continue
                    val text = if (voskRecognizer.acceptWaveForm(buffer, count)) {
                        JSONObject(voskRecognizer.result).optString("text", "")
                    } else {
                        JSONObject(voskRecognizer.partialResult).optString("partial", "")
                    }
                    if (containsWakeWord(text)) {
                        detected = true
                        break
                    }
                }
            } catch (e: Exception) {
                failed = !shuttingDown
            } finally {
                try { recorder?.stop() } catch (e: Exception) { /* already stopped */ }
                try { recorder?.release() } catch (e: Exception) { /* already released */ }
                audioRecord = null
                try { voskRecognizer?.close() } catch (e: Exception) { /* ignore */ }
                listeningForWake = false
            }
            if (shuttingDown) return@thread
            if (detected) {
                main.postDelayed({ onWakeWordDetected() }, 150)
            } else if (failed) {
                setStatus("MICROPHONE BUSY", "Microphone unavailable • retrying shortly")
                main.postDelayed({ startWakeListening() }, 5000)
            }
        }
    }

    private fun containsWakeWord(text: String): Boolean =
        text.isNotEmpty() && WAKE_REGEX.containsMatchIn(text)

    private fun onWakeWordDetected() {
        if (shuttingDown || listeningForCommand) return
        listeningForCommand = true
        setStatus("JARVIS ACTIVE", "Jarvis detected • listening for your command")
        speak("Yes, I'm listening.") { startCommandRecognition() }
    }

    // ---------------------------------------------------------------------------------------------
    // Command recognition and execution
    // ---------------------------------------------------------------------------------------------

    private fun startCommandRecognition() {
        if (shuttingDown) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speak("Speech recognition is unavailable on this phone.") { resumeWakeWord() }
            return
        }
        try {
            recognizer?.destroy()
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { setStatus("LISTENING…", "Listening for your command") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { setStatus("PROCESSING…", "Processing command") }
                override fun onError(error: Int) {
                    cancelWatchdog()
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        speak("I didn't catch that.") { resumeWakeWord() }
                    } else {
                        resumeWakeWord()
                    }
                }
                override fun onResults(results: Bundle?) {
                    cancelWatchdog()
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (phrase.isBlank()) resumeWakeWord() else handleCommand(phrase)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            sr.startListening(request)
            // If the speech service never answers, do not stay deaf forever.
            val watchdog = Runnable { resumeWakeWord() }
            commandWatchdog = watchdog
            main.postDelayed(watchdog, COMMAND_TIMEOUT_MS)
        } catch (e: Exception) {
            resumeWakeWord()
        }
    }

    private fun cancelWatchdog() {
        commandWatchdog?.let { main.removeCallbacks(it) }
        commandWatchdog = null
    }

    private fun handleCommand(phrase: String) {
        val command = phrase.trim()
        val lower = command.lowercase(Locale.ROOT)
        JarvisBus.update(transcript = "“$command”")
        if (STOP_PHRASES.any { lower.contains(it) }) {
            JarvisBus.update(response = "Going to standby.")
            speak("Going to standby.") { stopSelf() }
            return
        }
        setStatus("EXECUTING", "Executing: $command")
        val local = commands.execute(command)
        if (local != null) {
            JarvisBus.update(response = local)
            speak(local) { resumeWakeWord() }
        } else {
            setStatus("THINKING…", "Thinking • Gemini AI")
            thread(name = "jarvis-gemini-request") {
                val answer = GeminiClient(BuildConfig.GEMINI_API_KEY).ask(command)
                main.post {
                    JarvisBus.update(response = answer)
                    speak(answer) { resumeWakeWord() }
                }
            }
        }
    }

    private fun resumeWakeWord() {
        main.postDelayed({
            if (shuttingDown) return@postDelayed
            cancelWatchdog()
            listeningForCommand = false
            try { recognizer?.cancel(); recognizer?.destroy() } catch (e: Exception) { /* ignore */ }
            recognizer = null
            startWakeListening()
        }, 500)
    }

    // ---------------------------------------------------------------------------------------------
    // Text to speech
    // ---------------------------------------------------------------------------------------------

    override fun onInit(status: Int) {
        val engine = tts
        if (status == TextToSpeech.SUCCESS && engine != null) {
            val result = engine.setLanguage(Locale.forLanguageTag("en-IN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.getDefault())
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { finishUtterance(utteranceId) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { finishUtterance(utteranceId) }
                override fun onError(utteranceId: String?, errorCode: Int) { finishUtterance(utteranceId) }
            })
            ttsReady = true
        } else {
            ttsFailed = true
        }
        val queued = ArrayList(pendingSpeech)
        pendingSpeech.clear()
        queued.forEach { (message, after) -> speakNow(message, after) }
    }

    private fun finishUtterance(id: String?) {
        val callback = id?.let { utteranceCallbacks.remove(it) } ?: return
        main.post(callback)
    }

    private fun speak(message: String, after: (() -> Unit)? = null) {
        main.post { speakNow(message, after) }
    }

    private fun speakNow(message: String, after: (() -> Unit)?) {
        if (shuttingDown) return
        val engine = tts
        if (ttsFailed || engine == null) {
            after?.invoke()
            return
        }
        if (!ttsReady) {
            pendingSpeech.add(message to after)
            return
        }
        val clean = message.replace(Regex("[*#`_]"), "").take(3500)
        val id = "jarvis-${System.nanoTime()}"
        utteranceCallbacks[id] = after ?: {}
        if (engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            utteranceCallbacks.remove(id)
            after?.invoke()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Notification + lifecycle
    // ---------------------------------------------------------------------------------------------

    private fun setStatus(uiStatus: String, notificationText: String) {
        JarvisBus.update(status = uiStatus)
        updateNotification(notificationText)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "JARVIS voice assistant", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String = "Starting voice assistant"): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("SHIYAM'S JARVIS")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        if (shuttingDown) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        shuttingDown = true
        listeningForWake = false
        main.removeCallbacksAndMessages(null)
        try { audioRecord?.stop() } catch (e: Exception) { /* ignore */ }
        // Let the listener thread close its Recognizer before the model is freed.
        try { wakeThread?.join(1500) } catch (e: InterruptedException) { /* ignore */ }
        try { recognizer?.cancel(); recognizer?.destroy() } catch (e: Exception) { /* ignore */ }
        recognizer = null
        try { voskModel?.close() } catch (e: Exception) { /* ignore */ }
        voskModel = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        JarvisBus.update(status = JarvisBus.STANDBY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.shiyam.jarvis.ACTION_STOP"
        private const val CHANNEL_ID = "jarvis_voice_channel"
        private const val NOTIFICATION_ID = 7201
        private const val SAMPLE_RATE = 16000
        private const val COMMAND_TIMEOUT_MS = 20000L
        private const val MODEL_DIR_NAME = "vosk-model-small-en-us-0.15"
        private const val MODEL_ZIP_NAME = "vosk-model-small-en-us-0.15.zip"
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private val WAKE_REGEX = Regex("\\b(jarvis|jarvas|jarves|jar vis)\\b", RegexOption.IGNORE_CASE)
        private val STOP_PHRASES = listOf("stop listening", "go to sleep", "shutdown jarvis", "shut down jarvis", "goodbye jarvis")
    }
}
