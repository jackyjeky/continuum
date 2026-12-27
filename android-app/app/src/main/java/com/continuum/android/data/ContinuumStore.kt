package com.continuum.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.continuum.android.protocol.ChatMessage
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.protocol.PairedPC
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.util.UUID

private val Context.continuumDataStore: DataStore<Preferences> by preferencesDataStore(name = "continuum_prefs")

data class ContinuumPreferences(
    val deviceId: String = "",
    val pairedPC: PairedPC? = null,
    val autoAcceptTransfers: Boolean = false,
    val keepAwakeForeground: Boolean = true,
    val trackpadSensitivity: Double = 1.4,
    val naturalScroll: Boolean = true,
    val persistentServiceEnabled: Boolean = true,
    val chatMessages: List<ChatMessage> = emptyList()
)

class ContinuumStore(private val context: Context) {
    private object Keys {
        val DEVICE_ID = stringPreferencesKey("device_id")
        val PAIRED_PC = stringPreferencesKey("paired_pc")
        val AUTO_ACCEPT = booleanPreferencesKey("auto_accept_transfers")
        val KEEP_AWAKE = booleanPreferencesKey("keep_awake_foreground")
        val SENSITIVITY = doublePreferencesKey("trackpad_sensitivity")
        val NATURAL_SCROLL = booleanPreferencesKey("natural_scroll")
        val PERSISTENT_SERVICE = booleanPreferencesKey("persistent_service_enabled")
        val CHAT_HISTORY = stringPreferencesKey("chat_history_json")
    }

    val preferencesFlow: Flow<ContinuumPreferences> = context.continuumDataStore.data.map { prefs ->
        val pc = prefs[Keys.PAIRED_PC]?.let {
            runCatching { ContinuumProtocol.json.decodeFromString<PairedPC>(it) }.getOrNull()
        }
        val chat = prefs[Keys.CHAT_HISTORY]?.let {
            runCatching { ContinuumProtocol.json.decodeFromString<List<ChatMessage>>(it) }.getOrNull()
        } ?: emptyList()

        ContinuumPreferences(
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
            pairedPC = pc,
            autoAcceptTransfers = prefs[Keys.AUTO_ACCEPT] ?: false,
            keepAwakeForeground = prefs[Keys.KEEP_AWAKE] ?: true,
            trackpadSensitivity = prefs[Keys.SENSITIVITY] ?: 1.4,
            naturalScroll = prefs[Keys.NATURAL_SCROLL] ?: true,
            persistentServiceEnabled = prefs[Keys.PERSISTENT_SERVICE] ?: true,
            chatMessages = chat
        )
    }

    suspend fun getOrCreateDeviceId(): String {
        val current = context.continuumDataStore.data.first()[Keys.DEVICE_ID]
        if (!current.isNullOrBlank()) return current
        val fresh = UUID.randomUUID().toString()
        context.continuumDataStore.edit { it[Keys.DEVICE_ID] = fresh }
        return fresh
    }

    suspend fun savePairedPC(pc: PairedPC?) {
        context.continuumDataStore.edit { prefs ->
            if (pc == null) prefs.remove(Keys.PAIRED_PC)
            else prefs[Keys.PAIRED_PC] = ContinuumProtocol.json.encodeToString(pc)
        }
    }

    suspend fun setAutoAccept(enabled: Boolean) {
        context.continuumDataStore.edit { it[Keys.AUTO_ACCEPT] = enabled }
    }

    suspend fun setKeepAwake(enabled: Boolean) {
        context.continuumDataStore.edit { it[Keys.KEEP_AWAKE] = enabled }
    }

    suspend fun setTrackpadSensitivity(value: Double) {
        context.continuumDataStore.edit { it[Keys.SENSITIVITY] = value }
    }

    suspend fun setNaturalScroll(enabled: Boolean) {
        context.continuumDataStore.edit { it[Keys.NATURAL_SCROLL] = enabled }
    }

    suspend fun setPersistentService(enabled: Boolean) {
        context.continuumDataStore.edit { it[Keys.PERSISTENT_SERVICE] = enabled }
    }

    suspend fun saveChatMessages(messages: List<ChatMessage>) {
        val capped = messages.sortedBy { it.timestamp }.takeLast(200)
        context.continuumDataStore.edit {
            it[Keys.CHAT_HISTORY] = ContinuumProtocol.json.encodeToString(capped)
        }
    }
}
