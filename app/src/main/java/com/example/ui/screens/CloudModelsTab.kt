package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.cloud.CloudModelCatalog
import com.example.data.cloud.CloudModelSpec
import com.example.data.cloud.CloudProvider
import com.example.ui.PocketViewModel
import com.example.ui.appStrings

@Composable
fun CloudModelsTab(
    viewModel: PocketViewModel,
    onJumpToChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val s = appStrings()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val savedKeys = remember(settings.cloudApiKeysJson) {
        CloudModelCatalog.decodeKeys(settings.cloudApiKeysJson)
    }
    var editingProvider by remember { mutableStateOf<CloudProvider?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            s.cloudHeader(CloudModelCatalog.MODELS.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Text(
                        s.cloudHeaderDesc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    if (settings.activeCloudModelId.isNotBlank()) {
                        val activeSpec = CloudModelCatalog.findById(settings.activeCloudModelId)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "${s.currentCloudPrefix}${activeSpec?.displayName ?: settings.activeCloudModelId}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            OutlinedButton(
                                onClick = viewModel::clearActiveCloudModel,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("cloud_switch_back_local")
                            ) {
                                Text(s.switchBackLocal)
                            }
                        }
                    }
                }
            }
        }

        items(CloudModelCatalog.MODELS, key = { it.id }) { spec ->
            val isActive = settings.activeCloudModelId == spec.id
            val hasKey = savedKeys[spec.provider.name].orEmpty().isNotBlank()
            CloudModelCard(
                spec = spec,
                isActive = isActive,
                hasKey = hasKey,
                onConfigKey = { editingProvider = spec.provider },
                onUse = {
                    if (!hasKey) {
                        editingProvider = spec.provider
                    } else {
                        viewModel.selectCloudModel(spec.id)
                        onJumpToChat()
                    }
                }
            )
        }
    }

    editingProvider?.let { provider ->
        val existingKey = savedKeys[provider.name].orEmpty()
        var keyDraft by remember(provider, existingKey) { mutableStateOf(existingKey) }
        var showPlain by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { editingProvider = null },
            title = { Text(s.configKeyTitle(provider.label)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${provider.defaultBaseUrl}\n${s.cloudHeaderDesc}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text("API Key") },
                        placeholder = { Text(provider.keyPlaceholder) },
                        singleLine = true,
                        visualTransformation = if (showPlain) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPlain = !showPlain }) {
                                Icon(
                                    if (showPlain) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (showPlain) "Hide key" else "Show key"
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_api_key_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveCloudApiKey(provider, keyDraft)
                        editingProvider = null
                    },
                    modifier = Modifier.testTag("cloud_api_key_save")
                ) { Text(s.save) }
            },
            dismissButton = {
                TextButton(onClick = { editingProvider = null }) { Text(s.cancel) }
            }
        )
    }
}

@Composable
private fun CloudModelCard(
    spec: CloudModelSpec,
    isActive: Boolean,
    hasKey: Boolean,
    onConfigKey: () -> Unit,
    onUse: () -> Unit
) {
    val s = appStrings()
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            if (isActive) 1.5.dp else 1.dp,
            if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        spec.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${spec.provider.label} · ${spec.modelId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = when {
                        isActive -> MaterialTheme.colorScheme.primaryContainer
                        hasKey -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainer
                    }
                ) {
                    Text(
                        text = when {
                            isActive -> s.inUse
                            hasKey -> s.configuredKey
                            else -> s.pendingKey
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isActive -> MaterialTheme.colorScheme.primary
                            hasKey -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                CloudTag(spec.contextLabel)
                if (spec.supportsVision) CloudTag(if (s.isEn) "Multimodal" else "支持多模态")
                CloudTag(if (s.isEn) "Direct HTTPS" else "云端直连")
            }

            Text(
                spec.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onConfigKey,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cloud_key_btn_${spec.id}")
                ) {
                    Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (hasKey) s.editKey else s.configKey)
                }
                Button(
                    onClick = onUse,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("cloud_use_btn_${spec.id}")
                ) {
                    if (isActive) {
                        Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(s.goChat)
                    } else {
                        Text(if (hasKey) s.useThisModel else s.configAndUse)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudTag(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
