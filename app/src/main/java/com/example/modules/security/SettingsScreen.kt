package com.example.modules.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.modules.aiprovider.ProviderType
import com.example.modules.core.FeatureImplementationTracker
import com.example.modules.core.WorkstationViewModel
import com.example.modules.core.database.AIProviderEntity
import com.example.modules.designsystem.CompactHeaderBar
import com.example.modules.designsystem.HairlinePanel
import com.example.modules.designsystem.SectionLabel
import com.example.modules.designsystem.StatusPill
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldPrimary

@Composable
fun SettingsScreen(
    viewModel: WorkstationViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val isSyncingId by viewModel.isSyncingModels.collectAsStateWithLifecycle()
    val testResult by viewModel.providerTestResult.collectAsStateWithLifecycle()
    val backups by viewModel.backups.collectAsStateWithLifecycle()

    var showProviderDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<AIProviderEntity?>(null) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showTracker by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        CompactHeaderBar(
            title = "Settings, Providers & Security",
            subtitle = "Keystore Encryption · Model Router · PIN · Backups",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                if (settings?.pinEnabled == true) {
                    IconButton(onClick = viewModel::lockSession) {
                        Icon(Icons.Outlined.Lock, contentDescription = "Lock App")
                    }
                }
            }
        )

        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                SectionLabel(
                    text = "AI Providers (BYOK · Keystore Encrypted)",
                    trailing = {
                        OutlinedButton(
                            onClick = { editingProvider = null; showProviderDialog = true },
                            modifier = Modifier.testTag("settings_add_provider_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null)
                            Text("Add Provider")
                        }
                    }
                )
            }

            if (providers.isEmpty()) {
                item {
                    HairlinePanel {
                        Text(
                            "No AI providers added yet. Add your personal OpenAI, Anthropic Claude, Google Gemini, NVIDIA NIM, OpenRouter, or Custom OpenAI-compatible key.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            items(providers, key = { it.id }) { prov ->
                val latestTest = testResult?.takeIf { it.first == prov.id }?.second
                val modelCount = models.count { it.providerId == prov.id }
                val syncingThis = isSyncingId == prov.id
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("${prov.name} (${prov.providerType})", style = MaterialTheme.typography.titleSmall)
                                StatusPill("$modelCount models", CyanAccent, showDot = false)
                            }
                            Text("${prov.baseUrl} · Key ${prov.apiKeyPreview.ifBlank { "none" }}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = prov.isEnabled, onCheckedChange = { viewModel.toggleProvider(prov) })
                    }
                    latestTest?.let { res ->
                        Text(
                            res.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (res.success) EmeraldPrimary else CoralError
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { viewModel.testProviderConnection(prov) }) { Text("Test") }
                        TextButton(
                            onClick = { viewModel.syncProviderModels(prov) },
                            enabled = !syncingThis,
                            modifier = Modifier.testTag("settings_sync_models_${prov.id}")
                        ) {
                            Text(if (syncingThis) "Syncing..." else "Sync Models")
                        }
                        TextButton(onClick = { editingProvider = prov; showProviderDialog = true }) { Text("Edit") }
                        TextButton(onClick = { viewModel.deleteProvider(prov.id) }) { Text("Remove", color = CoralError) }
                    }
                }
            }

            item {
                SectionLabel("24/7 Autonomous Persistence & Preferences")
                Spacer(Modifier.height(6.dp))
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("1% Battery Persistence Override", style = MaterialTheme.typography.bodyMedium)
                            Text("Keep queued coding agents & WorkManager running down to 1% battery", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = settings?.allowLowBatteryExecution ?: true,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(allowLowBatteryExecution = v) } },
                            modifier = Modifier.testTag("settings_low_battery_switch")
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Endless Coding Loop (∞) Default", style = MaterialTheme.typography.bodyMedium)
                            Text("Run with rolling memory compaction until 100% done or stopped", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = settings?.endlessModeDefault ?: true,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(endlessModeDefault = v) } },
                            modifier = Modifier.testTag("settings_endless_default_switch")
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.openBatteryOptimizationSettings(context) },
                        modifier = Modifier.fillMaxWidth().testTag("settings_battery_whitelist_button")
                    ) {
                        Text("Open Android Battery Optimization Settings (Allow 24/7)")
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Dark Workstation Theme", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = settings?.darkTheme ?: true,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(darkTheme = v) } }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Automatic Model Router", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = settings?.autoModelRouting ?: true,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(autoModelRouting = v) } }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Authorize Termux Bridge", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = settings?.termuxAuthorized ?: false,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(termuxAuthorized = v) } }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Owner PIN Lock (${if (settings?.pinEnabled == true) "Enabled" else "Off"})", style = MaterialTheme.typography.bodyMedium)
                        Row {
                            TextButton(onClick = { showPinDialog = true }) { Text("Set PIN") }
                            if (settings?.pinEnabled == true) {
                                TextButton(onClick = viewModel::disableOwnerPin) { Text("Disable", color = CoralError) }
                            }
                        }
                    }
                }
            }

            item {
                SectionLabel(
                    text = "Backups (${backups.size})",
                    trailing = {
                        OutlinedButton(onClick = { viewModel.createBackup("manual_snapshot") }) {
                            Text("Create Backup")
                        }
                    }
                )
            }
            items(backups, key = { it.id }) { bkp ->
                HairlinePanel {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(bkp.name, style = MaterialTheme.typography.bodyMedium)
                            Text("${bkp.sizeBytes} bytes · secrets excluded", style = MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick = { viewModel.deleteBackup(bkp) }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete backup")
                        }
                    }
                }
            }

            item {
                HairlinePanel(onClick = { showTracker = !showTracker }) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Module Implementation Tracker (41 Modules)", style = MaterialTheme.typography.titleSmall)
                        StatusPill("${FeatureImplementationTracker.modules.size} Active", CyanAccent)
                    }
                    if (showTracker) {
                        Spacer(Modifier.height(8.dp))
                        FeatureImplementationTracker.modules.forEach { mod ->
                            Text("${mod.id}. ${mod.name} [${mod.status}] — ${mod.capabilitiesSummary}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }

    if (showProviderDialog) {
        val existing = editingProvider
        var selectedType by remember(existing) {
            mutableStateOf(
                existing?.let { runCatching { ProviderType.valueOf(it.providerType) }.getOrNull() } ?: ProviderType.OPENAI
            )
        }
        var name by remember(existing) { mutableStateOf(existing?.name ?: selectedType.label) }
        var baseUrl by remember(existing) { mutableStateOf(existing?.baseUrl ?: selectedType.defaultBaseUrl) }
        var apiKey by remember { mutableStateOf("") }
        var customModelId by remember { mutableStateOf("") }
        var showTypeMenu by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showProviderDialog = false },
            title = { Text(if (existing == null) "Add AI Provider" else "Edit ${existing.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showTypeMenu = true }) { Text("Type: ${selectedType.label}") }
                    DropdownMenu(expanded = showTypeMenu, onDismissRequest = { showTypeMenu = false }) {
                        ProviderType.entries.forEach { pt ->
                            DropdownMenuItem(text = { Text(pt.label) }, onClick = {
                                selectedType = pt
                                if (existing == null) {
                                    name = pt.label
                                    baseUrl = pt.defaultBaseUrl
                                }
                                showTypeMenu = false
                            })
                        }
                    }
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Display Name") }, singleLine = true)
                    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true)
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(if (existing == null) "API Key" else "New API Key (leave blank to keep)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.testTag("provider_apikey_input")
                    )
                    OutlinedTextField(value = customModelId, onValueChange = { customModelId = it }, label = { Text("Optional Custom Model ID") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveProvider(
                            existingId = existing?.id,
                            name = name,
                            type = selectedType,
                            baseUrl = baseUrl,
                            rawApiKey = apiKey,
                            modelId = customModelId,
                            timeoutSec = 60,
                            maxTokens = 8192,
                            supportsStreaming = true,
                            supportsTools = true,
                            supportsVision = true
                        )
                        showProviderDialog = false
                    },
                    modifier = Modifier.testTag("provider_save_button")
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showProviderDialog = false }) { Text("Cancel") } }
        )
    }

    if (showPinDialog) {
        var pinInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text("Set Owner PIN") },
            text = {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it },
                    label = { Text("Minimum 4 digits") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setOwnerPin(pinInput)
                        showPinDialog = false
                    },
                    enabled = pinInput.length >= 4
                ) { Text("Enable PIN") }
            },
            dismissButton = { TextButton(onClick = { showPinDialog = false }) { Text("Cancel") } }
        )
    }
}
