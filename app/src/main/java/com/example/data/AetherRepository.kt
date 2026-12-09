package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.aether.EndpointScanner
import com.example.model.AetherEndpoint
import com.example.model.AetherSettings
import com.example.model.OpenVpnProfile
import com.example.security.KeystoreCryptoManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.aetherDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "aetherst_ovpn_encrypted_prefs",
)

/**
 * Persists Aether settings, OpenVPN profiles (with secrets encrypted via Android Keystore
 * AES-256-GCM), and scanned endpoints using Jetpack DataStore.
 */
class AetherRepository(
  private val context: Context,
  private val crypto: KeystoreCryptoManager = KeystoreCryptoManager(),
) {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  private object Keys {
    val PROFILES_ENC = stringPreferencesKey("ovpn_profiles_enc")
    val SETTINGS_ENC = stringPreferencesKey("aether_settings_enc")
    val ENDPOINTS_JSON = stringPreferencesKey("aether_endpoints_json")
  }

  val profilesFlow: Flow<List<OpenVpnProfile>> =
    context.aetherDataStore.data.map { prefs ->
      val raw = prefs[Keys.PROFILES_ENC].orEmpty()
      if (raw.isEmpty()) {
        emptyList()
      } else {
        runCatching {
          val decrypted = crypto.decrypt(raw)
          json.decodeFromString<List<OpenVpnProfile>>(decrypted)
        }.getOrDefault(emptyList())
      }
    }

  val settingsFlow: Flow<AetherSettings> =
    context.aetherDataStore.data.map { prefs ->
      val raw = prefs[Keys.SETTINGS_ENC].orEmpty()
      if (raw.isEmpty()) {
        AetherSettings()
      } else {
        runCatching {
          val decrypted = crypto.decrypt(raw)
          json.decodeFromString<AetherSettings>(decrypted)
        }.getOrDefault(AetherSettings())
      }
    }

  val endpointsFlow: Flow<List<AetherEndpoint>> =
    context.aetherDataStore.data.map { prefs ->
      val raw = prefs[Keys.ENDPOINTS_JSON].orEmpty()
      if (raw.isEmpty()) {
        EndpointScanner.defaultEndpoints()
      } else {
        runCatching { json.decodeFromString<List<AetherEndpoint>>(raw) }
          .getOrDefault(EndpointScanner.defaultEndpoints())
      }
    }

  suspend fun saveProfiles(profiles: List<OpenVpnProfile>) {
    val serialized = json.encodeToString(profiles)
    val encrypted = crypto.encrypt(serialized)
    context.aetherDataStore.edit { prefs -> prefs[Keys.PROFILES_ENC] = encrypted }
  }

  suspend fun upsertProfile(profile: OpenVpnProfile) {
    context.aetherDataStore.edit { prefs ->
      val current =
        prefs[Keys.PROFILES_ENC]
          ?.takeIf { it.isNotEmpty() }
          ?.let { runCatching { json.decodeFromString<List<OpenVpnProfile>>(crypto.decrypt(it)) }.getOrNull() }
          ?: emptyList()
      val updated = current.filterNot { it.id == profile.id } + profile
      prefs[Keys.PROFILES_ENC] = crypto.encrypt(json.encodeToString(updated))
    }
  }

  suspend fun deleteProfile(profileId: String) {
    context.aetherDataStore.edit { prefs ->
      val current =
        prefs[Keys.PROFILES_ENC]
          ?.takeIf { it.isNotEmpty() }
          ?.let { runCatching { json.decodeFromString<List<OpenVpnProfile>>(crypto.decrypt(it)) }.getOrNull() }
          ?: emptyList()
      val updated = current.filterNot { it.id == profileId }
      prefs[Keys.PROFILES_ENC] = crypto.encrypt(json.encodeToString(updated))
    }
  }

  suspend fun saveSettings(settings: AetherSettings) {
    val encrypted = crypto.encrypt(json.encodeToString(settings))
    context.aetherDataStore.edit { prefs -> prefs[Keys.SETTINGS_ENC] = encrypted }
  }

  suspend fun saveEndpoints(endpoints: List<AetherEndpoint>) {
    context.aetherDataStore.edit { prefs -> prefs[Keys.ENDPOINTS_JSON] = json.encodeToString(endpoints) }
  }
}
