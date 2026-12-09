package com.example.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.aether.EndpointScanner
import com.example.data.AetherRepository
import com.example.model.AetherEndpoint
import com.example.model.AetherProtocol
import com.example.model.AetherSettings
import com.example.model.AppLanguage
import com.example.model.InstalledAppInfo
import com.example.model.OpenVpnChainMode
import com.example.model.OpenVpnProfile
import com.example.model.OpenVpnProfileSource
import com.example.model.OpenVpnProtocol
import com.example.model.TunnelStage
import com.example.model.TunnelTelemetry
import com.example.openvpn.OvpnConfigParser
import com.example.security.SecureUrlDownloader
import com.example.vpn.IpLeakVerifier
import com.example.vpn.TunnelController
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AetherUiState(
  val telemetry: TunnelTelemetry = TunnelTelemetry(),
  val settings: AetherSettings = AetherSettings(),
  val profiles: List<OpenVpnProfile> = emptyList(),
  val endpoints: List<AetherEndpoint> = EndpointScanner.defaultEndpoints(),
  val installedApps: List<InstalledAppInfo> = emptyList(),
  val isScanningEndpoints: Boolean = false,
  val isVerifyingIp: Boolean = false,
  val isImportingUrl: Boolean = false,
  val testingProfileIds: Set<String> = emptySet(),
  val statusBanner: String? = null,
  val statusBannerIsError: Boolean = false,
) {
  val selectedEndpoint: AetherEndpoint
    get() =
      endpoints.firstOrNull { it.id == settings.selectedEndpointId }
        ?: endpoints.firstOrNull { it.protocol == settings.activeProtocol }
        ?: endpoints.first()

  val selectedOpenVpnProfile: OpenVpnProfile?
    get() =
      profiles.firstOrNull { it.id == settings.selectedOpenVpnProfileId }
        ?: profiles.firstOrNull()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
  private val repository = AetherRepository(application.applicationContext)
  private val scanner = EndpointScanner()
  private val downloader = SecureUrlDownloader()
  private val ipVerifier = IpLeakVerifier()

  private data class TransientFlags(
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val isScanningEndpoints: Boolean = false,
    val isVerifyingIp: Boolean = false,
    val isImportingUrl: Boolean = false,
    val testingProfileIds: Set<String> = emptySet(),
    val statusBanner: String? = null,
    val statusBannerIsError: Boolean = false,
  )

  private val transient = MutableStateFlow(TransientFlags())

  init {
    loadInstalledApps()
  }

  val uiState: StateFlow<AetherUiState> =
    combine(
      TunnelController.telemetry,
      repository.settingsFlow,
      repository.profilesFlow,
      repository.endpointsFlow,
      transient,
    ) { telemetry, settings, profiles, endpoints, flags ->
      AetherUiState(
        telemetry = telemetry,
        settings = settings,
        profiles = profiles,
        endpoints = endpoints,
        installedApps = flags.installedApps,
        isScanningEndpoints = flags.isScanningEndpoints,
        isVerifyingIp = flags.isVerifyingIp,
        isImportingUrl = flags.isImportingUrl,
        testingProfileIds = flags.testingProfileIds,
        statusBanner = flags.statusBanner,
        statusBannerIsError = flags.statusBannerIsError,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = AetherUiState(),
    )

  fun loadInstalledApps() {
    viewModelScope.launch {
      val apps =
        withContext(Dispatchers.IO) {
          runCatching {
            val pm = getApplication<Application>().packageManager
            val myPkg = getApplication<Application>().packageName
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
              .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == myPkg) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                InstalledAppInfo(packageName = pkg, label = label)
              }
              .distinctBy { it.packageName }
              .sortedBy { it.label.lowercase() }
          }.getOrDefault(emptyList())
        }
      transient.update { it.copy(installedApps = apps) }
    }
  }

  fun selectLanguage(language: AppLanguage) {
    viewModelScope.launch {
      repository.saveSettings(uiState.value.settings.copy(language = language))
    }
  }

  fun startTunnel(context: Context) {
    val state = uiState.value
    val profile = state.selectedOpenVpnProfile
    val endpoint = state.selectedEndpoint
    if (
      (state.settings.openVpnMode == OpenVpnChainMode.ALWAYS ||
        state.settings.openVpnMode == OpenVpnChainMode.MANUAL) &&
        profile == null
    ) {
      showBanner(
        "OpenVPN profile required in ${state.settings.openVpnMode.title} mode. Import or add a server first.",
        isError = true,
      )
      return
    }
    TunnelController.startTunnel(
      context = context,
      settings = state.settings,
      endpoint = endpoint,
      openVpnProfile = profile,
    )
  }

  fun stopTunnel(context: Context) {
    TunnelController.stopTunnel(context)
  }

  fun connectWithSpecificProfile(context: Context, profile: OpenVpnProfile) {
    viewModelScope.launch {
      val current = uiState.value.settings
      val nextMode =
        if (current.openVpnMode == OpenVpnChainMode.OFF) {
          OpenVpnChainMode.MANUAL
        } else {
          current.openVpnMode
        }
      val updated =
        current.copy(
          selectedOpenVpnProfileId = profile.id,
          openVpnMode = nextMode,
        )
      repository.saveSettings(updated)
      TunnelController.startTunnel(
        context = context,
        settings = updated,
        endpoint = uiState.value.selectedEndpoint,
        openVpnProfile = profile,
      )
    }
  }

  fun selectProtocol(protocol: AetherProtocol) {
    viewModelScope.launch {
      val current = uiState.value.settings
      val matchingEp = uiState.value.endpoints.firstOrNull { it.protocol == protocol }
      repository.saveSettings(
        current.copy(
          activeProtocol = protocol,
          selectedEndpointId = matchingEp?.id ?: current.selectedEndpointId,
        ),
      )
    }
  }

  fun selectOpenVpnMode(mode: OpenVpnChainMode) {
    viewModelScope.launch {
      val current = uiState.value.settings
      repository.saveSettings(current.copy(openVpnMode = mode))
      if (mode == OpenVpnChainMode.ALWAYS && uiState.value.profiles.isEmpty()) {
        showBanner("ALWAYS mode enabled with Kill Switch. Add an OpenVPN server to connect.", false)
      }
    }
  }

  fun selectOpenVpnProfile(profileId: String) {
    viewModelScope.launch {
      val current = uiState.value.settings
      repository.saveSettings(current.copy(selectedOpenVpnProfileId = profileId))
    }
  }

  fun importOvpnFileContent(fileName: String, rawContent: String) {
    viewModelScope.launch {
      OvpnConfigParser.parse(
        rawConfig = rawContent,
        defaultName = fileName,
        sourceType = OpenVpnProfileSource.IMPORTED_FILE,
      ).onSuccess { profile ->
        repository.upsertProfile(profile)
        val curSettings = uiState.value.settings
        if (curSettings.selectedOpenVpnProfileId == null) {
          repository.saveSettings(curSettings.copy(selectedOpenVpnProfileId = profile.id))
        }
        showBanner("Imported OpenVPN profile '${profile.name}'", false)
      }.onFailure { err ->
        showBanner(err.message ?: "Failed to parse .ovpn file", true)
      }
    }
  }

  fun importOvpnFromUrl(profileName: String, url: String) {
    viewModelScope.launch {
      transient.update { it.copy(isImportingUrl = true) }
      val downloadRes = downloader.downloadOvpnConfig(url)
      downloadRes.onSuccess { raw ->
        OvpnConfigParser.parse(
          rawConfig = raw,
          defaultName = profileName.ifBlank { url.substringAfterLast('/').ifBlank { "Remote OpenVPN" } },
          sourceType = OpenVpnProfileSource.URL,
          sourceUrl = url.trim(),
        ).onSuccess { profile ->
          repository.upsertProfile(profile)
          val curSettings = uiState.value.settings
          if (curSettings.selectedOpenVpnProfileId == null) {
            repository.saveSettings(curSettings.copy(selectedOpenVpnProfileId = profile.id))
          }
          showBanner("Downloaded and validated '${profile.name}'", false)
        }.onFailure { parseErr ->
          showBanner(parseErr.message ?: "Downloaded configuration is invalid", true)
        }
      }.onFailure { err ->
        showBanner(err.message ?: "Failed to download configuration URL", true)
      }
      transient.update { it.copy(isImportingUrl = false) }
    }
  }

  fun saveManualProfile(
    existingId: String?,
    name: String,
    host: String,
    portText: String,
    protocol: OpenVpnProtocol,
    username: String,
    password: String,
    caCertPem: String,
    clientCertPem: String,
    clientKeyPem: String,
  ) {
    viewModelScope.launch {
      val port = portText.toIntOrNull() ?: 1194
      OvpnConfigParser.createManualProfile(
        name = name,
        host = host,
        port = port,
        protocol = protocol,
        username = username,
        password = password,
        caCertPem = caCertPem,
        clientCertPem = clientCertPem,
        clientKeyPem = clientKeyPem,
      ).onSuccess { created ->
        val finalProfile =
          if (existingId != null) {
            val prev = uiState.value.profiles.firstOrNull { it.id == existingId }
            created.copy(
              id = existingId,
              createdAtEpochMs = prev?.createdAtEpochMs ?: created.createdAtEpochMs,
              caCertPem = caCertPem.ifBlank { prev?.caCertPem.orEmpty() },
              clientCertPem = clientCertPem.ifBlank { prev?.clientCertPem.orEmpty() },
              clientKeyPem = clientKeyPem.ifBlank { prev?.clientKeyPem.orEmpty() },
              tlsAuthKeyPem = prev?.tlsAuthKeyPem.orEmpty(),
              tlsCryptKeyPem = prev?.tlsCryptKeyPem.orEmpty(),
            )
          } else {
            created
          }
        repository.upsertProfile(finalProfile)
        val curSettings = uiState.value.settings
        if (curSettings.selectedOpenVpnProfileId == null) {
          repository.saveSettings(curSettings.copy(selectedOpenVpnProfileId = finalProfile.id))
        }
        showBanner("Saved OpenVPN profile '${finalProfile.name}'", false)
      }.onFailure { err ->
        showBanner(err.message ?: "Invalid manual OpenVPN configuration", true)
      }
    }
  }

  fun attachExternalCertificate(profileId: String, kind: String, pemContent: String) {
    viewModelScope.launch {
      val profile = uiState.value.profiles.firstOrNull { it.id == profileId } ?: return@launch
      val updated =
        when (kind) {
          "ca" -> {
            val valid = runCatching { OvpnConfigParser.validateX509Certificates(pemContent) }
            if (valid.isFailure) {
              showBanner("Invalid X.509 CA certificate file", true)
              return@launch
            }
            profile.copy(caCertPem = pemContent)
          }
          "cert" -> {
            val valid = runCatching { OvpnConfigParser.validateX509Certificates(pemContent) }
            if (valid.isFailure) {
              showBanner("Invalid X.509 client certificate file", true)
              return@launch
            }
            profile.copy(clientCertPem = pemContent)
          }
          "key" -> profile.copy(clientKeyPem = pemContent)
          "tls-auth" -> profile.copy(tlsAuthKeyPem = pemContent)
          else -> profile
        }
      repository.upsertProfile(updated)
      showBanner("Attached $kind material to '${profile.name}'", false)
    }
  }

  fun renameProfile(profileId: String, newName: String) {
    viewModelScope.launch {
      val clean = newName.trim()
      if (clean.isEmpty()) return@launch
      val profile = uiState.value.profiles.firstOrNull { it.id == profileId } ?: return@launch
      repository.upsertProfile(profile.copy(name = clean))
      showBanner("Renamed server to '$clean'", false)
    }
  }

  fun deleteProfile(profileId: String) {
    viewModelScope.launch {
      repository.deleteProfile(profileId)
      val curSettings = uiState.value.settings
      if (curSettings.selectedOpenVpnProfileId == profileId) {
        val next = uiState.value.profiles.firstOrNull { it.id != profileId }?.id
        repository.saveSettings(curSettings.copy(selectedOpenVpnProfileId = next))
      }
      showBanner("Deleted OpenVPN profile", false)
    }
  }

  fun testProfileConnectivity(profile: OpenVpnProfile) {
    viewModelScope.launch {
      transient.update { it.copy(testingProfileIds = it.testingProfileIds + profile.id) }
      val tested = TunnelController.testOpenVpnServerConnectivity(profile)
      repository.upsertProfile(tested)
      transient.update { it.copy(testingProfileIds = it.testingProfileIds - profile.id) }
      val msg =
        if (tested.lastTestSuccess == true) {
          "${tested.name}: reachable (${tested.resolvedIp ?: tested.host}, ${tested.lastLatencyMs ?: 0}ms)"
        } else {
          "${tested.name}: unreachable or blocked"
        }
      showBanner(msg, isError = tested.lastTestSuccess != true)
    }
  }

  fun scanEndpoints() {
    viewModelScope.launch {
      transient.update { it.copy(isScanningEndpoints = true) }
      val results = scanner.scanEndpoints(uiState.value.endpoints)
      repository.saveEndpoints(results)
      transient.update { it.copy(isScanningEndpoints = false) }
      val verifiedCount = results.count { it.dataPlaneVerified }
      showBanner("Endpoint scan complete: $verifiedCount/${results.size} data-plane verified", false)
    }
  }

  fun addCustomEndpoint(label: String, address: String, portText: String, protocol: AetherProtocol) {
    viewModelScope.launch {
      val cleanAddr = address.trim()
      val port = portText.toIntOrNull()?.coerceIn(1, 65535) ?: protocol.defaultPort
      if (cleanAddr.isEmpty()) {
        showBanner("Endpoint address cannot be empty", true)
        return@launch
      }
      val newEp =
        AetherEndpoint(
          id = "ep_${UUID.randomUUID().toString().take(8)}",
          label = label.ifBlank { cleanAddr },
          address = cleanAddr,
          port = port,
          protocol = protocol,
          region = "Custom",
        )
      val probed = scanner.probeSingleEndpoint(newEp)
      repository.saveEndpoints(uiState.value.endpoints + probed)
      showBanner("Added endpoint ${probed.label}", false)
    }
  }

  fun selectEndpoint(endpoint: AetherEndpoint) {
    viewModelScope.launch {
      val current = uiState.value.settings
      repository.saveSettings(
        current.copy(
          selectedEndpointId = endpoint.id,
          activeProtocol = endpoint.protocol,
        ),
      )
    }
  }

  fun verifyIpAndLeaks() {
    viewModelScope.launch {
      transient.update { it.copy(isVerifyingIp = true) }
      val state = uiState.value
      val profile =
        if (state.telemetry.stage == TunnelStage.OPENVPN_CONNECTED) {
          state.telemetry.selectedOpenVpnProfile ?: state.selectedOpenVpnProfile
        } else {
          null
        }
      val result =
        ipVerifier.verify(
          expectedOpenVpnProfile = profile,
          ipv6ProtectionEnabled = state.settings.ipv6LeakProtection,
          configuredDns = listOf(state.settings.customDnsPrimary, state.settings.customDnsSecondary),
        )
      TunnelController.setVerificationResult(result)
      transient.update { it.copy(isVerifyingIp = false) }
      showBanner(
        if (result.verified) {
          "Verified exit IP ${result.publicIp} (${result.country})"
        } else {
          result.errorMessage ?: "IP / leak verification check failed"
        },
        isError = !result.verified,
      )
    }
  }

  fun updateSettings(transform: (AetherSettings) -> AetherSettings) {
    viewModelScope.launch {
      repository.saveSettings(transform(uiState.value.settings))
    }
  }

  fun clearBanner() {
    transient.update { it.copy(statusBanner = null) }
  }

  private fun showBanner(message: String, isError: Boolean) {
    transient.update { it.copy(statusBanner = message, statusBannerIsError = isError) }
  }
}
