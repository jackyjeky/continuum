package com.continuum.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.continuum.android.ContinuumApplication
import com.continuum.android.protocol.SmsMessage

class SmsBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val pdus = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (pdus.isNullOrEmpty()) return

        val address = pdus.first().displayOriginatingAddress ?: "Unknown"
        val timestamp = pdus.first().timestampMillis
        val fullBody = pdus.joinToString("") { it.displayMessageBody ?: "" }
        if (fullBody.isBlank()) return

        val repo = SmsRepository(context.applicationContext)
        val threadId = repo.resolveThreadIdForAddress(address) ?: address
        val msg = SmsMessage(
            id = "rx-$timestamp-${address.hashCode()}",
            threadId = threadId,
            address = address,
            contactName = repo.lookupContactName(address),
            body = fullBody,
            timestamp = timestamp,
            direction = "incoming",
            status = "received",
            read = false
        )
        ContinuumApplication.getController(context.applicationContext).onIncomingSms(msg)
    }
}
