package com.davidlang.cameracast

import android.content.Context
import android.util.Base64
import com.henry.kite.airplay.pairing.PairingCredentials
import com.henry.kite.airplay.pairing.PairingProtocol
import com.henry.kite.airplay.session.CredentialStore
import org.json.JSONObject

/** App-private pairing store for the AirPlay sender. */
class AirPlayStore(context: Context) : CredentialStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override suspend fun load(receiverId: String): PairingCredentials? {
        val raw = prefs.getString(pairKey(receiverId), null) ?: return null
        return runCatching { decode(raw) }.getOrNull()
    }

    override suspend fun save(receiverId: String, credentials: PairingCredentials, receiverName: String?) {
        val edit = prefs.edit().putString(pairKey(receiverId), encode(credentials))
        if (receiverName != null) edit.putString(nameKey(receiverId), receiverName)
        edit.commit()
    }

    override suspend fun forget(receiverId: String) {
        prefs.edit().remove(pairKey(receiverId)).commit()
    }

    override suspend fun pairedReceiverIds(): Set<String> =
        prefs.all.keys.filter { it.startsWith(PAIR_PREFIX) }.map { it.removePrefix(PAIR_PREFIX) }.toSet()

    override suspend fun receiverName(receiverId: String): String? =
        prefs.getString(nameKey(receiverId), null)

    override suspend fun forgetReceiver(receiverId: String) {
        prefs.edit()
            .remove(pairKey(receiverId))
            .remove(nameKey(receiverId))
            .remove(passwordKey(receiverId))
            .commit()
    }

    override suspend fun loadPassword(receiverId: String): String? =
        prefs.getString(passwordKey(receiverId), null)

    override suspend fun savePassword(receiverId: String, password: String) {
        prefs.edit().putString(passwordKey(receiverId), password).commit()
    }

    override suspend fun forgetPassword(receiverId: String) {
        prefs.edit().remove(passwordKey(receiverId)).commit()
    }

    private fun pairKey(id: String) = PAIR_PREFIX + id
    private fun nameKey(id: String) = NAME_PREFIX + id
    private fun passwordKey(id: String) = PASSWORD_PREFIX + id

    private fun encode(credentials: PairingCredentials): String = JSONObject().apply {
        put("clientId", credentials.clientId)
        put("clientSeed", credentials.clientSeed.toBase64())
        put("receiverPublicKey", credentials.receiverPublicKey.toBase64())
        put("receiverId", credentials.receiverId)
        put("protocol", credentials.protocol.name)
    }.toString()

    private fun decode(raw: String): PairingCredentials {
        val json = JSONObject(raw)
        return PairingCredentials(
            clientId = json.getString("clientId"),
            clientSeed = json.getString("clientSeed").fromBase64(),
            receiverPublicKey = json.getString("receiverPublicKey").fromBase64(),
            receiverId = json.getString("receiverId"),
            protocol = PairingProtocol.fromStored(json.optString("protocol")),
        )
    }

    private fun ByteArray.toBase64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

    private fun String.fromBase64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)

    private companion object {
        const val PREFS = "airplay_pairings"
        const val PAIR_PREFIX = "pairing/"
        const val NAME_PREFIX = "name/"
        const val PASSWORD_PREFIX = "password/"
    }
}
