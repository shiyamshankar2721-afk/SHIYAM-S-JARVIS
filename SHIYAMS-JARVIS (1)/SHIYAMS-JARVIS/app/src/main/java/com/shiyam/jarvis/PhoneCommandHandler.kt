package com.shiyam.jarvis

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneCommandHandler(private val context: Context) {
    private var flashlightOn = false

    /** Returns the spoken reply, or null when the command is not a phone action (so Gemini can answer). */
    fun execute(command: String): String? {
        val raw = command.trim()
        val text = raw.lowercase(Locale.ROOT)
            .replace(Regex("^(hey |ok )?jarvis[, ]*"), "")
            .replace(Regex("[?.!]+$"), "")
            .trim()
        return try {
            when {
                isAppControl(text) -> appControl(text)
                text.contains("flashlight") || text.contains("torch") -> flashlight(text)
                text.contains("volume up") || text.contains("increase volume") || text.contains("louder") -> volume(true)
                text.contains("volume down") || text.contains("decrease volume") || text.contains("quieter") -> volume(false)
                text.contains("battery") -> battery()
                isTimeQuestion(text) ->
                    "The time is ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())}."
                text.startsWith("call ") || text.startsWith("phone ") || text.startsWith("dial ") -> callSomeone(text)
                isTextMessage(text) -> textSomeone(text)
                text.contains("today's date") || text.contains("what date") || text.contains("what day") || text == "date" ->
                    "Today is ${SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())}."
                text.contains("alarm") && (text.contains("set") || text.contains("wake me")) -> createAlarm(text)
                text.contains("open youtube") -> openApp("com.google.android.youtube", "YouTube")
                text.contains("youtube") || text.startsWith("play ") -> youtubeSearch(text)
                text.contains("open whatsapp") -> openApp("com.whatsapp", "WhatsApp")
                text.startsWith("whatsapp ") || text.startsWith("send whatsapp") -> shareWhatsApp(raw)
                text.startsWith("navigate to ") || text.startsWith("directions to ") || text.startsWith("take me to ") -> navigate(text)
                text.contains("open camera") -> launch(Intent("android.media.action.IMAGE_CAPTURE"), "Opening camera.")
                text.contains("open settings") -> launch(Intent(Settings.ACTION_SETTINGS), "Opening settings.")
                text.contains("open calendar") -> openCalendar()
                text.startsWith("create event") || text.startsWith("add event") -> createCalendarEvent(text)
                text.contains("open clock") -> launch(Intent(AlarmClock.ACTION_SHOW_ALARMS), "Opening clock.")
                text.startsWith("open ") || text.startsWith("launch ") || text.startsWith("start ") -> openAnyApp(text)
                else -> null
            }
        } catch (e: Exception) {
            "I couldn't complete that action. Please check the required app or permission."
        }
    }

    // ---- Calls and SMS ---------------------------------------------------------------------------

    private fun isTimeQuestion(t: String): Boolean =
        t == "time" || t.contains("current time") || t.contains("time now") ||
            (t.length <= 30 && Regex("\\btime\\b").containsMatchIn(t) && Regex("^(what|tell|show|say|do you)").containsMatchIn(t))

    private fun isTextMessage(t: String): Boolean =
        Regex("^(send (a |an )?(text|sms|message)( message)?( to)?|text|sms|message)\\s+\\S+").containsMatchIn(t)

    /** Opens the dialer with the number filled in; you press the green call button to confirm. */
    private fun callSomeone(t: String): String {
        val who = t.replace(Regex("^(call|phone|dial)\\s+"), "").trim()
        if (who.isBlank()) return "Who should I call?"
        val number = resolveNumber(who) ?: return noContactMessage(who)
        return launch(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))),
            "Calling $who. Press the call button to confirm."
        )
    }

    /** Opens the SMS composer with the message filled in; you press Send to confirm. */
    private fun textSomeone(t: String): String {
        val rest = t.replace(Regex("^(send (a |an )?(text|sms|message)( message)?( to)?|text|sms|message)\\s+"), "").trim()
        val split = Regex("\\s+(saying|that says|says|with message|that)\\s+").find(rest)
        val who: String
        val body: String
        if (split != null) {
            who = rest.substring(0, split.range.first).trim()
            body = rest.substring(split.range.last + 1).trim()
        } else {
            who = rest.substringBefore(' ').trim()
            body = rest.substringAfter(' ', "").trim()
        }
        if (who.isBlank()) return "Who should I message?"
        val number = resolveNumber(who) ?: return noContactMessage(who)
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number)))
            .putExtra("sms_body", body)
        return launch(intent, "Message to $who is ready. Press Send to confirm.")
    }

    /** A spoken phone number, or a contact name looked up in the address book. */
    private fun resolveNumber(who: String): String? {
        val digits = who.replace(Regex("[\\s-]"), "")
        if (digits.matches(Regex("\\+?\\d{3,15}"))) return digits
        if (!hasContactsPermission()) return null
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$who%"),
            null
        ) ?: return null
        cursor.use { return if (it.moveToFirst()) it.getString(0) else null }
    }

    private fun hasContactsPermission(): Boolean =
        context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun noContactMessage(who: String): String =
        if (!hasContactsPermission()) "I need contacts permission to find $who. Open JARVIS, tap Activate and allow contacts."
        else "I couldn't find $who in your contacts."

    // ---- Control of other apps (needs the JARVIS accessibility service) ----------------------------

    private fun isAppControl(t: String): Boolean =
        t == "home" || t == "back" || t.startsWith("go home") || t.startsWith("go back") ||
            t.contains("home screen") || t.contains("recent apps") || t.contains("recents") ||
            t.startsWith("scroll ") || t.startsWith("swipe ") ||
            t.contains("notification panel") || t.contains("open notifications") ||
            t.contains("lock the phone") || t.contains("lock screen") || t.contains("lock my phone") ||
            t.contains("screenshot") ||
            t.startsWith("click ") || t.startsWith("tap ") || t.startsWith("press ") ||
            t.startsWith("type ")

    private fun appControl(t: String): String {
        val a = JarvisAccessibilityService.instance
            ?: return "Please enable JARVIS in Accessibility settings first. Open the JARVIS app and tap Enable App Control."
        return when {
            t == "home" || t.startsWith("go home") || t.contains("home screen") ->
                if (a.home()) "Going home." else "I couldn't do that."
            t == "back" || t.startsWith("go back") -> if (a.back()) "Going back." else "I couldn't do that."
            t.contains("recent") -> if (a.recents()) "Showing recent apps." else "I couldn't do that."
            t.contains("notification") -> if (a.notifications()) "Opening notifications." else "I couldn't do that."
            t.contains("lock") -> if (a.lockScreen()) "Locking the screen." else "I can't lock the screen on this phone."
            t.contains("screenshot") -> if (a.screenshot()) "Taking a screenshot." else "I can't take a screenshot on this phone."
            t.startsWith("scroll ") || t.startsWith("swipe ") -> {
                val dir = listOf("up", "down", "left", "right").firstOrNull { Regex("\\b$it\\b").containsMatchIn(t) }
                if (dir != null && a.swipe(dir)) "Scrolling $dir." else "Say scroll up, down, left or right."
            }
            t.startsWith("type ") -> {
                val words = t.removePrefix("type ").trim()
                if (words.isBlank()) "What should I type?"
                else if (a.typeText(words)) "Typed." else "I couldn't find a text box to type in."
            }
            else -> {
                val label = t.replace(Regex("^(click|tap|press)( on)?( the)?\\s+"), "").trim()
                when {
                    label.isBlank() -> "What should I tap?"
                    BLOCKED_TAPS.any { label.contains(it) } ->
                        "For safety I won't tap $label by voice. Please do that one yourself."
                    a.clickText(label) -> "Tapped $label."
                    else -> "I couldn't find $label on the screen."
                }
            }
        }
    }

    private fun openAnyApp(t: String): String? {
        val name = t.replace(Regex("^(open|launch|start)\\s+(the\\s+)?(app\\s+)?"), "").trim()
        if (name.isBlank()) return null
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(main, 0)
            .map { it to it.loadLabel(pm).toString().lowercase(Locale.ROOT) }
            .filter { it.second == name || it.second.contains(name) || name.contains(it.second) }
            .minByOrNull { kotlin.math.abs(it.second.length - name.length) }
            ?: return null // not an installed app name: let Gemini answer ("open ended" questions)
        val launchIntent = pm.getLaunchIntentForPackage(match.first.activityInfo.packageName) ?: return null
        return launch(launchIntent, "Opening ${match.second}.")
    }

    private fun flashlight(text: String): String {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "This phone does not expose a flashlight."
        flashlightOn = when {
            Regex("\\boff\\b").containsMatchIn(text) -> false
            Regex("\\bon\\b").containsMatchIn(text) -> true
            else -> !flashlightOn
        }
        manager.setTorchMode(id, flashlightOn)
        return if (flashlightOn) "Flashlight turned on." else "Flashlight turned off."
    }

    private fun volume(up: Boolean): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        repeat(2) {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                if (it == 0) AudioManager.FLAG_SHOW_UI else 0
            )
        }
        return if (up) "Media volume increased." else "Media volume decreased."
    }

    private fun battery(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (level in 0..100) "Battery is at $level percent." else "I couldn't read the battery level."
    }

    private fun createAlarm(text: String): String {
        // Speech engines write "6 a.m." — normalise to "6 am".
        val clean = text.replace(Regex("\\b([ap])\\.?m\\.?"), "$1m")
        val match = Regex("(\\d{1,2})(?:[:\\s](\\d{2}))?\\s*(am|pm)?").find(clean)
            ?: return "Please say a time, for example: set alarm for 6 AM."
        var hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].ifBlank { "0" }.toInt()
        val meridiem = match.groupValues[3]
        if (meridiem == "pm" && hour < 12) hour += 12
        if (meridiem == "am" && hour == 12) hour = 0
        if (hour > 23 || minute > 59) return "I couldn't understand that time. Try: set alarm for 6:30 AM."
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS alarm")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return launch(intent, "Setting an alarm for ${String.format(Locale.US, "%02d:%02d", hour, minute)}.")
    }

    private fun youtubeSearch(text: String): String {
        val q = text
            .replace(Regex("^(play|search|youtube)\\s+"), "")
            .replace(Regex("\\s+(on|in)\\s+youtube$"), "")
            .replace(Regex("^youtube\\s*"), "")
            .trim()
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")
        )
        return launch(intent, if (q.isBlank()) "Opening YouTube." else "Searching YouTube for $q.")
    }

    private fun shareWhatsApp(command: String): String {
        val message = command.replace(
            Regex("(?i)^(jarvis[, ]*)?(send whatsapp message|send whatsapp|whatsapp)\\s*"), ""
        ).trim()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, message)
            setPackage("com.whatsapp")
        }
        return launch(intent, "WhatsApp is open. Choose the contact and press Send to confirm.")
    }

    private fun navigate(text: String): String {
        val place = text.replace(Regex("^(navigate to|directions to|take me to)\\s+"), "").trim()
        if (place.isBlank()) return "Where would you like to go?"
        return launch(
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(place)}")),
            "Showing $place on the map."
        )
    }

    private fun openCalendar(): String {
        val uri = CalendarContract.CONTENT_URI.buildUpon()
            .appendPath("time")
            .appendPath(System.currentTimeMillis().toString())
            .build()
        return launch(Intent(Intent.ACTION_VIEW, uri), "Opening calendar.")
    }

    private fun createCalendarEvent(text: String): String {
        val title = text.replace(Regex("^(create|add) event\\s*"), "").ifBlank { "New JARVIS event" }
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.Events.DESCRIPTION, "Created with JARVIS")
        return launch(intent, "Opening the calendar event form. Review the details and save the event.")
    }

    private fun openApp(packageName: String, label: String): String {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return "$label is not installed."
        return launch(intent, "Opening $label.")
    }

    /**
     * Android blocks apps from starting activities while they are in the background. JARVIS can start
     * them directly when its screen is visible (or, on Android 10-14, when "Display over other apps"
     * is allowed). Otherwise it posts a heads-up notification and the user taps it to continue.
     */
    private fun launch(intent: Intent, message: String): String {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val canStartDirectly = JarvisBus.activityVisible ||
            JarvisAccessibilityService.instance != null ||
            (Build.VERSION.SDK_INT < 35 && Settings.canDrawOverlays(context))
        if (canStartDirectly) {
            context.startActivity(intent)
            return message
        }
        postTapToContinue(intent, message)
        return "I've put a notification on your screen. Tap it to continue."
    }

    private fun postTapToContinue(intent: Intent, message: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(ACTION_CHANNEL_ID, "JARVIS actions", NotificationManager.IMPORTANCE_HIGH)
        )
        val pending = PendingIntent.getActivity(
            context, System.currentTimeMillis().toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, ACTION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("JARVIS")
            .setContentText("$message Tap to continue.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(ACTION_NOTIFICATION_ID, notification)
    }

    private companion object {
        val BLOCKED_TAPS = listOf(
            "pay", "send money", "transfer", "buy", "purchase", "place order", "confirm payment",
            "delete", "uninstall", "factory reset", "erase"
        )
        const val ACTION_CHANNEL_ID = "jarvis_action_channel"
        const val ACTION_NOTIFICATION_ID = 7202
    }
}
