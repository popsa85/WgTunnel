package dev.awgproxy.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Mode(val title: String, val hint: String) {
    ALL("Все приложения", "По маршрутам выбранного туннеля"),
    INCLUDE("Только выбранные", "Остальные работают без VPN"),
    EXCLUDE("Все, кроме выбранных", "Выбранные работают без VPN")
}

class Saved(val name: String, val config: String) {
    val profile = Profile(config)
    val kind = if (profile.protocol is dev.awgproxy.shared.Protocol.Amnezia) "AmneziaWG" else "WireGuard"
}

data class Library(
    val entries: List<Saved> = emptyList(),
    val selected: String? = null,
    val mode: Mode = Mode.ALL,
    val included: Set<String> = emptySet(),
    val excluded: Set<String> = emptySet(),
    val haptics: Boolean = true,
    val bits: Boolean = false
) {
    val current get() = entries.find { it.name == selected }
    val packages get() = when (mode) {
        Mode.ALL -> emptySet()
        Mode.INCLUDE -> included
        Mode.EXCLUDE -> excluded
    }
    fun withPackages(set: Set<String>) = when (mode) {
        Mode.INCLUDE -> copy(included = set)
        Mode.EXCLUDE -> copy(excluded = set)
        Mode.ALL -> this
    }
}

class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("tunnels", Context.MODE_PRIVATE)
    private val alias = "awgproxy.profiles.v1"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
            .setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    fun read(): Library {
        val raw = prefs.getString("v1", null) ?: return Library()
        val data = Base64.decode(raw, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, data, 0, 12))
        val json = JSONObject(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
        fun packages(field: String) = json.getJSONArray(field).let { a ->
            List(a.length()) { a.getString(it) }.toSet()
        }
        val items = json.getJSONArray("profiles")
        return Library(List(items.length()) {
            val item = items.getJSONObject(it)
            Saved(item.getString("name"), item.getString("config"))
        }, json.optString("current").ifBlank { null }, Mode.valueOf(json.getString("mode")),
            packages("include"), packages("exclude"), json.optBoolean("haptics", true), json.optBoolean("bits", false))
    }

    fun write(value: Library) {
        val profiles = JSONArray()
        value.entries.forEach { profiles.put(JSONObject().put("name", it.name).put("config", it.config)) }
        val json = JSONObject().put("profiles", profiles).put("current", value.selected.orEmpty())
            .put("mode", value.mode.name).put("include", JSONArray(value.included))
            .put("exclude", JSONArray(value.excluded)).put("haptics", value.haptics).put("bits", value.bits)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(!prefs.contains("v1")))
        val data = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        check(prefs.edit().putString("v1", Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }
}
