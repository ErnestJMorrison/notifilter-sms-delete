package co.adityarajput.notifilter.utils

import android.service.notification.StatusBarNotification
import co.adityarajput.notifilter.data.models.Action
import co.adityarajput.notifilter.data.models.Intents
import co.adityarajput.notifilter.data.models.Notification
import co.adityarajput.notifilter.data.models.SmsDeleteMode
import co.adityarajput.notifilter.services.NotificationListener
import co.adityarajput.notifilter.services.Preferences
import co.adityarajput.notifilter.services.SmsDeleteAccessibility
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit

/**
 * NotiFilter SMS: entry point for the DELETE_SMS action.
 *
 * Nothing here runs unless a filter with the DELETE_SMS action matches a notification.
 */
object SmsDelete {
    private const val TAG = "SmsDelete"

    /** @return whether the action was started (used to decide if a hit is registered) */
    fun execute(
        listener: NotificationListener,
        action: Action.DELETE_SMS,
        sbn: StatusBarNotification,
        notification: Notification,
        intents: Intents,
        scope: CoroutineScope,
    ): Boolean {
        if (notification.content.isBlank()) {
            Logger.e(TAG, "Notification has no text; can't identify the SMS")
            return false
        }

        return when (action.mode) {
            SmsDeleteMode.ROOT -> {
                scope.launch(Dispatchers.IO) {
                    val deleted = RootSms.delete(notification.title, notification.content, sbn.postTime)
                    if (deleted) withContext(Dispatchers.Main) { listener.dismissNotification(sbn.key) }
                }
                true
            }

            SmsDeleteMode.SHIZUKU -> {
                scope.launch(Dispatchers.IO) {
                    val deleted = ShizukuSms.delete(listener, notification.title, notification.content, sbn.postTime)
                    if (deleted) withContext(Dispatchers.Main) { listener.dismissNotification(sbn.key) }
                }
                true
            }

            SmsDeleteMode.ACCESSIBILITY -> {
                val queued = SmsDeleteAccessibility.enqueue(
                    SmsDeleteAccessibility.Job(sbn.key, intents, notification.title, notification.content),
                )
                if (!queued) Logger.e(TAG, "SMS delete Accessibility service is not enabled")
                queued
            }
        }
    }
}

/**
 * Root mode: plain `su` via ProcessBuilder (no root libraries).
 * Each deletion uses a single `su` process, fed commands over stdin.
 */
object RootSms {
    private const val TAG = "RootSms"
    private const val END = "__NF_SMS_END__"

    const val STATUS_UNKNOWN = 0
    const val STATUS_GRANTED = 1
    const val STATUS_UNAVAILABLE = 2

    /** Runs `su -c id` once and stores the result in [Preferences.rootStatus]. Call off the main thread. */
    fun checkRoot(): Boolean {
        val granted = try {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val finished = p.waitFor(15, TimeUnit.SECONDS)
            val out = if (finished) p.inputStream.bufferedReader().readText() else ""
            if (!finished) p.destroy()
            finished && p.exitValue() == 0 && out.contains("uid=0")
        } catch (e: Exception) {
            Logger.i(TAG, "su not available: ${e.message}")
            false
        }
        Preferences.rootStatus = if (granted) STATUS_GRANTED else STATUS_UNAVAILABLE
        return granted
    }

    /**
     * Finds the SMS that matches the notification (text + sender + time window) and deletes it.
     * Call off the main thread.
     */
    fun delete(title: String, text: String, postTime: Long): Boolean {
        val process = try {
            ProcessBuilder("su").redirectErrorStream(true).start()
        } catch (e: Exception) {
            Logger.e(TAG, "su not available", e)
            Preferences.rootStatus = STATUS_UNAVAILABLE
            return false
        }

        // INFO: Watchdog so a stuck su prompt never hangs the IO thread
        val watchdog = Thread {
            try {
                Thread.sleep(30_000)
                process.destroy()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }

        try {
            val input = OutputStreamWriter(process.outputStream)
            val output = BufferedReader(InputStreamReader(process.inputStream))

            fun exec(command: String): List<String>? {
                input.write("$command; echo $END\n")
                input.flush()
                val lines = mutableListOf<String>()
                while (true) {
                    val line = output.readLine() ?: return null
                    if (line == END) return lines
                    lines += line
                }
            }

            val deleted = SmsDb.deleteMatching(
                TAG, title, text, postTime,
                onShellDead = {
                    Logger.e(TAG, "su session ended (root denied?)")
                    Preferences.rootStatus = STATUS_UNAVAILABLE
                },
                onShellAlive = { Preferences.rootStatus = STATUS_GRANTED },
                exec = ::exec,
            )

            input.write("exit\n")
            input.flush()
            return deleted
        } catch (e: Exception) {
            Logger.e(TAG, "Root delete failed", e)
            return false
        } finally {
            watchdog.interrupt()
            process.destroy()
        }
    }
}

/**
 * Shared by root and Shizuku modes: finds the SMS in `content://sms` that matches the notification
 * (text, sender number when the title is a number, and a -2/+1 min window around the notification)
 * using the `content` shell command, deletes it by `_id` and verifies.
 */
internal object SmsDb {
    data class Sms(val id: Long, val date: Long, val address: String, val body: String)

    private val ROW_REGEX = Regex(
        "^Row: \\d+ _id=(\\d+), date=(\\d+), address=(.*?), body=(.*)$",
        RegexOption.DOT_MATCHES_ALL,
    )

    private fun normalize(s: String) = s.replace(Regex("\\s+"), " ").trim().removeSuffix("…").trim()
    private fun digits(s: String) = s.filter { it.isDigit() }

    private fun matches(sms: Sms, title: String, text: String): Boolean {
        val body = normalize(sms.body)
        val content = normalize(text)
        if (body.isEmpty() || content.isEmpty()) return false
        val textMatches = body == content ||
                body.startsWith(content) ||
                (content.length >= 12 && body.contains(content)) ||
                (body.length >= 12 && content.startsWith(body))
        if (!textMatches) return false

        // INFO: If the notification title is a phone number, also require the sender to match.
        // If it is a contact or business name, rely on the text and the time window.
        val titleDigits = digits(title)
        val addressDigits = digits(sms.address)
        if (titleDigits.length >= 5 && addressDigits.length >= 5) {
            val n = minOf(7, titleDigits.length, addressDigits.length)
            return titleDigits.takeLast(n) == addressDigits.takeLast(n)
        }
        return true
    }

    private fun parseRows(lines: List<String>): List<Sms> {
        val rows = mutableListOf<StringBuilder>()
        for (line in lines) {
            if (line.startsWith("Row: ")) rows += StringBuilder(line)
            else rows.lastOrNull()?.append('\n')?.append(line)
        }
        return rows.mapNotNull { sb ->
            ROW_REGEX.matchEntire(sb)?.groupValues?.let {
                Sms(it[1].toLong(), it[2].toLong(), it[3], it[4])
            }
        }
    }

    /**
     * @param exec runs one shell command and returns its output lines, or null if the shell died
     * @return whether the SMS was deleted
     */
    fun deleteMatching(
        tag: String,
        title: String,
        text: String,
        postTime: Long,
        onShellDead: () -> Unit = {},
        onShellAlive: () -> Unit = {},
        exec: (String) -> List<String>?,
    ): Boolean {
        val since = postTime - 2 * 60_000L
        val until = postTime + 60_000L
        var target: Sms? = null

        // INFO: Messages may write the SMS slightly after posting the notification; retry briefly.
        for (attempt in 0 until 4) {
            val lines = exec(
                "content query --uri content://sms --projection _id:date:address:body " +
                        "--where \"date>=$since AND date<=$until\" --sort \"date DESC\"",
            ) ?: run {
                onShellDead()
                return false
            }
            onShellAlive()
            target = parseRows(lines).firstOrNull { matches(it, title, text) }
            if (target != null) break
            Thread.sleep(1500)
        }

        if (target == null) {
            Logger.i(tag, "No SMS matched notification from \"$title\"")
            return false
        }

        exec("content delete --uri content://sms/${target.id}") ?: return false
        val check = exec("content query --uri content://sms/${target.id} --projection _id") ?: return false
        val deleted = check.none { it.startsWith("Row: ") }
        Logger.i(tag, if (deleted) "Deleted SMS ${target.id}" else "SMS ${target.id} still present")
        return deleted
    }
}
