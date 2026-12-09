package com.example.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.OpenVpnProfile
import com.example.model.OpenVpnProtocol
import com.example.model.TunnelStage
import com.example.ui.AetherUiState
import com.example.ui.components.StatusPill
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.LocalAetherStatusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpenVpnManagerScreen(
  state: AetherUiState,
  onImportFile: (name: String, content: String) -> Unit,
  onImportUrl: (name: String, url: String) -> Unit,
  onSaveManual: (
    existingId: String?,
    name: String,
    host: String,
    port: String,
    proto: OpenVpnProtocol,
    user: String,
    pass: String,
    caPem: String,
    certPem: String,
    keyPem: String,
  ) -> Unit,
  onAttachCert: (profileId: String, kind: String, pem: String) -> Unit,
  onSelectProfile: (String) -> Unit,
  onConnectProfile: (OpenVpnProfile) -> Unit,
  onDisconnect: () -> Unit,
  onTestProfile: (OpenVpnProfile) -> Unit,
  onRenameProfile: (String, String) -> Unit,
  onDeleteProfile: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val strings = LocalAppStrings.current
  val context = LocalContext.current
  var showUrlDialog by remember { mutableStateOf(false) }
  var showManualDialog by remember { mutableStateOf(false) }
  var editingProfile by remember { mutableStateOf<OpenVpnProfile?>(null) }
  var renamingProfile by remember { mutableStateOf<OpenVpnProfile?>(null) }
  var pendingAttachTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

  val ovpnPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
      if (uri != null) {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        val fileName = resolveDisplayName(context, uri) ?: "Imported Profile"
        if (!text.isNullOrBlank()) {
          onImportFile(fileName, text)
        }
      }
    }

  val certPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
      val target = pendingAttachTarget
      pendingAttachTarget = null
      if (uri != null && target != null) {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        if (!text.isNullOrBlank()) {
          onAttachCert(target.first, target.second, text)
        }
      }
    }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Column(
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = strings.openVpnProfilesTitle,
          style = MaterialTheme.typography.headlineSmall,
        )
        Text(
          text = strings.openVpnProfilesSubtitle,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = { ovpnPicker.launch(arrayOf("*/*")) },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("import_ovpn_button"),
          ) {
            Icon(Icons.Filled.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(strings.importOvpnButton, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          OutlinedButton(
            onClick = { showUrlDialog = true },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("add_url_button"),
          ) {
            Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(strings.addUrlButton, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          OutlinedButton(
            onClick = {
              editingProfile = null
              showManualDialog = true
            },
            modifier = Modifier.minimumInteractiveComponentSize().testTag("add_manual_button"),
          ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(strings.manualButton, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }

    if (state.profiles.isEmpty()) {
      item {
        Card(
          modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.VpnLock,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(44.dp),
            )
            Text(
              text = strings.emptyProfilesTitle,
              style = MaterialTheme.typography.titleLarge,
            )
            Text(
              text = strings.emptyProfilesBody,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    } else {
      items(state.profiles, key = { it.id }) { profile ->
        val isSelected = state.selectedOpenVpnProfile?.id == profile.id
        val isConnectedThis =
          state.telemetry.stage == TunnelStage.OPENVPN_CONNECTED &&
            state.telemetry.selectedOpenVpnProfile?.id == profile.id
        val isTesting = state.testingProfileIds.contains(profile.id)

        OpenVpnProfileCard(
          profile = profile,
          isSelected = isSelected,
          isConnected = isConnectedThis,
          isTesting = isTesting,
          downloadBps = if (isConnectedThis) state.telemetry.downloadBps else 0L,
          uploadBps = if (isConnectedThis) state.telemetry.uploadBps else 0L,
          onSelect = { onSelectProfile(profile.id) },
          onConnectOrDisconnect = {
            if (isConnectedThis) onDisconnect() else onConnectProfile(profile)
          },
          onTest = { onTestProfile(profile) },
          onAttachCert = { kind ->
            pendingAttachTarget = profile.id to kind
            certPicker.launch(arrayOf("*/*"))
          },
          onEdit = {
            editingProfile = profile
            showManualDialog = true
          },
          onRename = { renamingProfile = profile },
          onDelete = { onDeleteProfile(profile.id) },
          modifier = Modifier.widthIn(max = 640.dp),
        )
      }
    }
  }

  if (showUrlDialog) {
    AddUrlDialog(
      isLoading = state.isImportingUrl,
      onDismiss = { showUrlDialog = false },
      onConfirm = { name, url ->
        onImportUrl(name, url)
        showUrlDialog = false
      },
    )
  }

  if (showManualDialog) {
    ManualProfileDialog(
      existing = editingProfile,
      onDismiss = { showManualDialog = false },
      onSave = { name, host, port, proto, user, pass, ca, cert, key ->
        onSaveManual(editingProfile?.id, name, host, port, proto, user, pass, ca, cert, key)
        showManualDialog = false
      },
    )
  }

  renamingProfile?.let { target ->
    RenameProfileDialog(
      currentName = target.name,
      onDismiss = { renamingProfile = null },
      onConfirm = { newName ->
        onRenameProfile(target.id, newName)
        renamingProfile = null
      },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenVpnProfileCard(
  profile: OpenVpnProfile,
  isSelected: Boolean,
  isConnected: Boolean,
  isTesting: Boolean,
  downloadBps: Long,
  uploadBps: Long,
  onSelect: () -> Unit,
  onConnectOrDisconnect: () -> Unit,
  onTest: () -> Unit,
  onAttachCert: (String) -> Unit,
  onEdit: () -> Unit,
  onRename: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val strings = LocalAppStrings.current
  val statusColors = LocalAetherStatusColors.current
  val borderColor =
    when {
      isConnected -> statusColors.openVpnConnected
      isSelected -> MaterialTheme.colorScheme.primary
      else -> MaterialTheme.colorScheme.outlineVariant
    }

  Card(
    onClick = onSelect,
    modifier = modifier.fillMaxWidth().testTag("ovpn_profile_card_${profile.id}"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(if (isSelected || isConnected) 1.5.dp else 1.dp, borderColor),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(text = profile.name, style = MaterialTheme.typography.titleMedium)
          Text(
            text = "${profile.host}:${profile.port} • ${profile.protocol.name} • ${profile.cipher}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        StatusPill(
          label =
            when {
              isConnected -> strings.statusConnected
              isSelected -> strings.statusSelected
              else -> profile.sourceType.name
            },
          color =
            if (isConnected) statusColors.openVpnConnected
            else if (isSelected) MaterialTheme.colorScheme.primary
            else statusColors.openVpnDisconnected,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          text = "${strings.labelIp}: ${profile.resolvedIp ?: "—"}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = "${strings.labelLatency}: ${profile.lastLatencyMs?.let { "${it}ms" } ?: "—"}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        profile.detectedCountry?.let { country ->
          Text(
            text = "${strings.labelLocation}: $country",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      if (isConnected) {
        Text(
          text = "↓ ${formatSpeed(downloadBps)}   ↑ ${formatSpeed(uploadBps)}",
          style = MaterialTheme.typography.labelMedium,
          color = statusColors.openVpnConnected,
        )
      }

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Button(
          onClick = onConnectOrDisconnect,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("ovpn_connect_${profile.id}"),
        ) {
          Icon(
            imageVector = if (isConnected) Icons.Filled.Stop else Icons.Filled.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(if (isConnected) strings.disconnect else strings.connect)
        }

        OutlinedButton(
          onClick = onTest,
          enabled = !isTesting,
          modifier = Modifier.minimumInteractiveComponentSize().testTag("ovpn_test_${profile.id}"),
        ) {
          if (isTesting) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
          }
          Spacer(modifier = Modifier.width(4.dp))
          Text(strings.testButton)
        }

        IconButton(onClick = { onAttachCert("ca") }, modifier = Modifier.minimumInteractiveComponentSize()) {
          Icon(Icons.Filled.AttachFile, contentDescription = strings.attachCaCd)
        }
        IconButton(onClick = onEdit, modifier = Modifier.minimumInteractiveComponentSize()) {
          Icon(Icons.Filled.Edit, contentDescription = strings.editServerCd)
        }
        IconButton(onClick = onRename, modifier = Modifier.minimumInteractiveComponentSize()) {
          Icon(Icons.Filled.DriveFileRenameOutline, contentDescription = strings.renameServerCd)
        }
        IconButton(onClick = onDelete, modifier = Modifier.minimumInteractiveComponentSize()) {
          Icon(
            Icons.Filled.Delete,
            contentDescription = strings.deleteServerCd,
            tint = MaterialTheme.colorScheme.error,
          )
        }
      }
    }
  }
}

@Composable
private fun AddUrlDialog(
  isLoading: Boolean,
  onDismiss: () -> Unit,
  onConfirm: (name: String, url: String) -> Unit,
) {
  val strings = LocalAppStrings.current
  var name by remember { mutableStateOf("") }
  var url by remember { mutableStateOf("https://") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(strings.addUrlDialogTitle) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text(strings.profileNameOptional) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = url,
          onValueChange = { url = it },
          label = { Text(strings.httpsOvpnUrlLabel) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("ovpn_url_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onConfirm(name, url) },
        enabled = !isLoading && url.startsWith("https://"),
      ) {
        Text(strings.downloadSaveButton)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(strings.cancelButton) }
    },
  )
}

@Composable
private fun ManualProfileDialog(
  existing: OpenVpnProfile?,
  onDismiss: () -> Unit,
  onSave: (
    name: String,
    host: String,
    port: String,
    proto: OpenVpnProtocol,
    user: String,
    pass: String,
    caPem: String,
    certPem: String,
    keyPem: String,
  ) -> Unit,
) {
  val strings = LocalAppStrings.current
  var name by remember { mutableStateOf(existing?.name ?: "") }
  var host by remember { mutableStateOf(existing?.host ?: "") }
  var port by remember { mutableStateOf(existing?.port?.toString() ?: "1194") }
  var protocol by remember { mutableStateOf(existing?.protocol ?: OpenVpnProtocol.UDP) }
  var username by remember { mutableStateOf(existing?.username ?: "") }
  var password by remember { mutableStateOf(existing?.password ?: "") }
  var caCertPem by remember { mutableStateOf(existing?.caCertPem ?: "") }
  var clientCertPem by remember { mutableStateOf(existing?.clientCertPem ?: "") }
  var clientKeyPem by remember { mutableStateOf(existing?.clientKeyPem ?: "") }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (existing == null) strings.manualDialogTitle else strings.editDialogTitle) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text(strings.serverLabel) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = host,
          onValueChange = { host = it },
          label = { Text(strings.serverAddressLabel) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("manual_host_input"),
        )
        OutlinedTextField(
          value = port,
          onValueChange = { port = it.filter { ch -> ch.isDigit() } },
          label = { Text(strings.portLabel) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OpenVpnProtocol.entries.forEach { p ->
            FilterChip(
              selected = protocol == p,
              onClick = { protocol = p },
              label = { Text(p.name) },
            )
          }
        }
        OutlinedTextField(
          value = username,
          onValueChange = { username = it },
          label = { Text(strings.usernameOptional) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = password,
          onValueChange = { password = it },
          label = { Text(strings.passwordOptional) },
          visualTransformation = PasswordVisualTransformation(),
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = caCertPem,
          onValueChange = { caCertPem = it },
          label = { Text(strings.caCertPemOptional) },
          maxLines = 4,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = clientCertPem,
          onValueChange = { clientCertPem = it },
          label = { Text(strings.clientCertPemOptional) },
          maxLines = 3,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = clientKeyPem,
          onValueChange = { clientKeyPem = it },
          label = { Text(strings.clientKeyPemOptional) },
          maxLines = 3,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onSave(name, host, port, protocol, username, password, caCertPem, clientCertPem, clientKeyPem)
        },
        enabled = host.isNotBlank(),
      ) {
        Text(strings.saveButton)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(strings.cancelButton) }
    },
  )
}

@Composable
private fun RenameProfileDialog(
  currentName: String,
  onDismiss: () -> Unit,
  onConfirm: (String) -> Unit,
) {
  val strings = LocalAppStrings.current
  var name by remember { mutableStateOf(currentName) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(strings.renameDialogTitle) },
    text = {
      OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        label = { Text(strings.serverNameLabel) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
    },
    confirmButton = {
      Button(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(strings.renameButton) }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(strings.cancelButton) }
    },
  )
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? {
  return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
    if (idx != -1 && cursor.moveToFirst()) cursor.getString(idx) else null
  }
}
