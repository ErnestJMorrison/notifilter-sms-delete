package co.adityarajput.notifilter.services

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import co.adityarajput.notifilter.data.models.Intents
import co.adityarajput.notifilter.utils.Logger

/**
 * NotiFilter SMS: opt-in Accessibility Service that deletes an SMS in Google Messages
 * by driving its UI (open conversation -> long-press message -> Delete -> confirm -> Home).
 *
 * It is idle by default: it subscribes to no accessibility events at all unless a delete
 * job is queued, and unsubscribes again as soon as the queue is empty.
 * Only works while the device is unlocked; jobs that arrive while locked wait (up to
 * [MAX_JOB_AGE_MS]) for the next unlock.
 */
@SuppressLint("AccessibilityPolicy")
class SmsDeleteAccessibility : AccessibilityService() {
    data class Job(
        val sbnKey: String,
        val intents: Intents,
        val title: String,
        val text: String,
        val queuedAt: Long = SystemClock.elapsedRealtime(),
    )

    private enum class Step { OPENING, LONG_PRESSING, PRESSING_DELETE, CONFIRMING }

    companion object {
        private const val TAG = "SmsDeleteA11y"
        const val MESSAGES_PACKAGE = "com.google.android.apps.messaging"

        private const val MAX_JOB_AGE_MS = 30 * 60_000L
        private const val JOB_TIMEOUT_MS = 25_000L
        private const val STEP_TIMEOUT_MS = 7_000L
        private const val TICK_MS = 400L

        private val DELETE_VIEW_IDS = listOf(
            "$MESSAGES_PACKAGE:id/action_delete",
            "$MESSAGES_PACKAGE:id/delete",
            "$MESSAGES_PACKAGE:id/delete_message",
            "$MESSAGES_PACKAGE:id/action_delete_message",
        )
        private const val CONFIRM_VIEW_ID = "android:id/button1"
        private val MORE_OPTIONS_LABELS = listOf("More options", "More")

        @Volatile
        private var instance: SmsDeleteAccessibility? = null

        val isRunning get() = instance != null

        /** @return false if the service is not enabled */
        fun enqueue(job: Job): Boolean {
            val service = instance ?: return false
            service.handler.post { service.add(job) }
            return true
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Job>()
    private var current: Job? = null
    private var step = Step.OPENING
    private var jobStartedAt = 0L
    private var stepStartedAt = 0L
    private var triedMoreOptions = false
    private var listening = false
    private var unlockReceiverRegistered = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (current == null) return
            tick()
            if (current != null) handler.postDelayed(this, TICK_MS)
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.postDelayed({ maybeStart() }, 800)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        listening = true // INFO: Force the first update to unsubscribe from all events
        setListening(false)
        Logger.i(TAG, "Connected (idle)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (current != null) tick()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (instance == this) instance = null
        handler.removeCallbacksAndMessages(null)
        queue.clear()
        current = null
        unregisterUnlockReceiver()
    }

    /** Subscribe to window events only while a job is running. */
    private fun setListening(on: Boolean) {
        if (listening == on && !on) return
        val info = serviceInfo ?: return
        info.eventTypes = if (on)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        else 0
        serviceInfo = info
        listening = on
    }

    private fun add(job: Job) {
        queue.addLast(job)
        Logger.i(TAG, "Queued delete for \"${job.title}\" (${queue.size} pending)")
        maybeStart()
    }

    private fun isDeviceUsable(): Boolean {
        val power = getSystemService(POWER_SERVICE) as PowerManager
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        return power.isInteractive && !keyguard.isKeyguardLocked
    }

    private fun maybeStart() {
        if (current != null) return
        val now = SystemClock.elapsedRealtime()
        queue.removeAll { now - it.queuedAt > MAX_JOB_AGE_MS }

        if (queue.isEmpty()) {
            setListening(false)
            unregisterUnlockReceiver()
            return
        }

        if (!isDeviceUsable()) {
            Logger.i(TAG, "Device locked; waiting for unlock")
            registerUnlockReceiver()
            return
        }
        unregisterUnlockReceiver()

        val job = queue.removeFirst()
        current = job
        jobStartedAt = now
        triedMoreOptions = false
        setStep(Step.OPENING)
        setListening(true)
        if (job.intents.main == null) {
            finish(false, "Notification has no content intent")
            return
        }
        try {
            job.intents.launchMain()
        } catch (e: Exception) {
            Logger.e(TAG, "Couldn't open conversation", e)
            finish(false, "Couldn't open conversation")
            return
        }
        handler.postDelayed(tickRunnable, TICK_MS)
    }

    private fun setStep(newStep: Step) {
        step = newStep
        stepStartedAt = SystemClock.elapsedRealtime()
    }

    private fun tick() {
        val job = current ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - jobStartedAt > JOB_TIMEOUT_MS || now - stepStartedAt > STEP_TIMEOUT_MS) {
            finish(false, "Timed out at $step")
            return
        }

        val root = rootInActiveWindow ?: return
        val inMessages = root.packageName?.toString() == MESSAGES_PACKAGE
        val labels = Preferences.smsDeleteLabels.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        when (step) {
            Step.OPENING -> if (inMessages) setStep(Step.LONG_PRESSING)

            Step.LONG_PRESSING -> {
                if (!inMessages) return
                val node = findMessageNode(root, job.text) ?: return
                if (longClick(node)) setStep(Step.PRESSING_DELETE)
            }

            Step.PRESSING_DELETE -> {
                if (!inMessages) return
                val delete = findDeleteButton(root, labels)
                if (delete != null) {
                    if (click(delete)) setStep(Step.CONFIRMING)
                } else if (!triedMoreOptions && now - stepStartedAt > 1500) {
                    // INFO: Delete may be hidden in the overflow menu of the selection toolbar
                    findByLabel(root, MORE_OPTIONS_LABELS, contentDescriptionOnly = true)?.let {
                        triedMoreOptions = click(it)
                    }
                }
            }

            Step.CONFIRMING -> {
                if (now - stepStartedAt < 300) return
                val confirm = findConfirmButton(root, labels) ?: return
                if (click(confirm)) finish(true, "Deleted")
            }
        }
    }

    private fun finish(success: Boolean, reason: String) {
        val job = current
        handler.removeCallbacks(tickRunnable)
        current = null
        if (job != null) {
            if (success) {
                Logger.i(TAG, "$reason: SMS from \"${job.title}\"")
                if (NotificationListener.isServiceInitialized)
                    NotificationListener.instance.dismissNotification(job.sbnKey)
            } else {
                Logger.e(TAG, "$reason: SMS from \"${job.title}\" was not deleted")
            }
            // INFO: Leave Google Messages
            handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 600)
        }
        handler.postDelayed({ maybeStart() }, 1500)
    }

    // region Node lookup

    private fun AccessibilityNodeInfo.clickableAncestor(longClick: Boolean): AccessibilityNodeInfo? {
        var node: AccessibilityNodeInfo? = this
        var depth = 0
        while (node != null && depth < 8) {
            if (if (longClick) node.isLongClickable else node.isClickable) return node
            node = node.parent
            depth++
        }
        return null
    }

    private fun longClick(node: AccessibilityNodeInfo) =
        node.clickableAncestor(longClick = true)
            ?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true

    private fun click(node: AccessibilityNodeInfo) =
        node.clickableAncestor(longClick = false)
            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

    /** The newest (bottom-most) visible node whose text contains the start of the SMS. */
    private fun findMessageNode(root: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        val normalized = text.replace(Regex("\\s+"), " ").trim().removeSuffix("…")
        val candidates = listOf(normalized.take(40), normalized.take(15))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        for (snippet in candidates) {
            val nodes = root.findAccessibilityNodeInfosByText(snippet)
                .filter { it.isVisibleToUser && !it.isEditable }
            if (nodes.isNotEmpty()) {
                return nodes.maxByOrNull { node -> Rect().also { node.getBoundsInScreen(it) }.bottom }
            }
        }
        return null
    }

    private fun matchesLabel(value: CharSequence?, labels: List<String>) =
        value != null && labels.any { value.toString().trim().equals(it, ignoreCase = true) }

    private fun findByLabel(
        root: AccessibilityNodeInfo,
        labels: List<String>,
        contentDescriptionOnly: Boolean = false,
    ): AccessibilityNodeInfo? {
        for (label in labels) {
            val found = root.findAccessibilityNodeInfosByText(label).firstOrNull {
                it.isVisibleToUser && (matchesLabel(it.contentDescription, labels) ||
                        (!contentDescriptionOnly && matchesLabel(it.text, labels)))
            }
            if (found != null) return found
        }
        return null
    }

    private fun findDeleteButton(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        for (id in DELETE_VIEW_IDS) {
            root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }?.let { return it }
        }
        return findByLabel(root, labels, contentDescriptionOnly = true)
            ?: findByLabel(root, labels)
    }

    private fun findConfirmButton(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        root.findAccessibilityNodeInfosByViewId(CONFIRM_VIEW_ID).firstOrNull {
            it.isVisibleToUser && matchesLabel(it.text, labels)
        }?.let { return it }

        // INFO: Compose dialogs: a button whose text is the label (not the toolbar icon, which only has a description)
        for (label in labels) {
            root.findAccessibilityNodeInfosByText(label).firstOrNull {
                it.isVisibleToUser && matchesLabel(it.text, labels)
            }?.let { return it }
        }
        return null
    }

    // endregion

    private fun registerUnlockReceiver() {
        if (unlockReceiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        unlockReceiverRegistered = true
    }

    private fun unregisterUnlockReceiver() {
        if (!unlockReceiverRegistered) return
        try {
            unregisterReceiver(unlockReceiver)
        } catch (_: Exception) {
        }
        unlockReceiverRegistered = false
    }
}
