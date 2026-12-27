package com.continuum.android.service

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import com.continuum.android.protocol.SmsMessage
import com.continuum.android.protocol.SmsThread
import java.util.concurrent.ConcurrentHashMap

class SmsRepository(private val context: Context) {
    private val contactCache = ConcurrentHashMap<String, String>()

    fun listThreads(limit: Int = 50): List<SmsThread> {
        if (!PermissionHelpers.hasSmsPermissions(context)) return emptyList()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ
        )
        val map = linkedMapOf<String, MutableList<RawSmsRow>>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                val maxRows = (limit * 20).coerceIn(200, 2000)
                var count = 0
                while (c.moveToNext() && count < maxRows) {
                    count++
                    val tid = c.getString(1) ?: "0"
                    val addr = c.getString(2) ?: "Unknown"
                    val body = c.getString(3) ?: ""
                    val date = c.getLong(4)
                    val read = c.getInt(5) == 1
                    val list = map.getOrPut(tid) { mutableListOf() }
                    list.add(RawSmsRow(tid, addr, body, date, read))
                }
            }
        }
        return map.entries
            .take(limit)
            .mapNotNull { (tid, rows) ->
                val latest = rows.firstOrNull() ?: return@mapNotNull null
                val unread = rows.count { !it.read }
                SmsThread(
                    threadId = tid,
                    address = latest.address,
                    contactName = lookupContactName(latest.address),
                    snippet = latest.body,
                    timestamp = latest.date,
                    unreadCount = unread,
                    messageCount = rows.size
                )
            }
            .sortedByDescending { it.timestamp }
    }

    fun listMessages(threadId: String, limit: Int = 80): List<SmsMessage> {
        if (!PermissionHelpers.hasSmsPermissions(context)) return emptyList()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ
        )
        val results = mutableListOf<SmsMessage>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId),
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                while (c.moveToNext() && results.size < limit) {
                    val id = c.getString(0) ?: continue
                    val tid = c.getString(1) ?: threadId
                    val addr = c.getString(2) ?: "Unknown"
                    val body = c.getString(3) ?: ""
                    val date = c.getLong(4)
                    val type = c.getInt(5)
                    val read = c.getInt(6) == 1
                    val isIncoming = type == Telephony.Sms.MESSAGE_TYPE_INBOX
                    results.add(
                        SmsMessage(
                            id = id,
                            threadId = tid,
                            address = addr,
                            contactName = lookupContactName(addr),
                            body = body,
                            timestamp = date,
                            direction = if (isIncoming) "incoming" else "outgoing",
                            status = if (isIncoming) "received" else "sent",
                            read = read
                        )
                    )
                }
            }
        }
        return results.sortedBy { it.timestamp }
    }

    fun findLatestIncoming(): SmsMessage? {
        if (!PermissionHelpers.hasSmsPermissions(context)) return null
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ
        )
        return runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    val addr = c.getString(2) ?: "Unknown"
                    SmsMessage(
                        id = c.getString(0) ?: "",
                        threadId = c.getString(1) ?: addr,
                        address = addr,
                        contactName = lookupContactName(addr),
                        body = c.getString(3) ?: "",
                        timestamp = c.getLong(4),
                        direction = "incoming",
                        status = "received",
                        read = c.getInt(5) == 1
                    )
                } else null
            }
        }.getOrNull()
    }

    fun sendSms(address: String, body: String): Result<SmsMessage> {
        if (!PermissionHelpers.hasSmsPermissions(context)) {
            return Result.failure(SecurityException("SMS permissions not granted."))
        }
        return runCatching {
            val manager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = manager.divideMessage(body)
            if (parts.size > 1) {
                manager.sendMultipartTextMessage(address, null, parts, null, null)
            } else {
                manager.sendTextMessage(address, null, body, null, null)
            }
            val threadId = resolveThreadIdForAddress(address) ?: address
            SmsMessage(
                id = "out-${System.currentTimeMillis()}",
                threadId = threadId,
                address = address,
                contactName = lookupContactName(address),
                body = body,
                timestamp = System.currentTimeMillis(),
                direction = "outgoing",
                status = "sent",
                read = true
            )
        }
    }

    fun resolveThreadIdForAddress(address: String): String? {
        return runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID),
                "${Telephony.Sms.ADDRESS} = ?",
                arrayOf(address),
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    fun lookupContactName(address: String): String? {
        if (address.isBlank() || !PermissionHelpers.hasContactsPermission(context)) return null
        contactCache[address]?.let { return it.ifEmpty { null } }
        val found = runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        contactCache[address] = found ?: ""
        return found
    }

    private data class RawSmsRow(
        val threadId: String,
        val address: String,
        val body: String,
        val date: Long,
        val read: Boolean
    )
}
