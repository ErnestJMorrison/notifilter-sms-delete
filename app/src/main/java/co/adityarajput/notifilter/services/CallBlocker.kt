package co.adityarajput.notifilter.services

import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager
import co.adityarajput.notifilter.utils.CallBlock

/**
 * NotiFilter SMS: bound by the system only while a call is being screened (needs the
 * call-screening role). Rejects incoming calls whose number starts with a saved prefix.
 * Blocked calls stay in the call log; no notification is shown.
 */
class CallBlocker : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val block = try {
            details.callDirection == Call.Details.DIRECTION_INCOMING &&
                details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED &&
                CallBlock.isEnabled(this) &&
                CallBlock.matches(
                    details.handle?.schemeSpecificPart ?: "",
                    CallBlock.prefixes(this),
                    CallBlock.homeCallingCode(this),
                )
        } catch (e: Exception) {
            false
        }
        val response = CallResponse.Builder()
        if (block) {
            response.setDisallowCall(true)
                .setRejectCall(true)
                .setSkipCallLog(false)
                .setSkipNotification(true)
            CallBlock.incrementBlocked(this)
        }
        respondToCall(details, response.build())
    }
}
