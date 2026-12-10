package vegabobo.dsusideloader.ui.sdialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import vegabobo.dsusideloader.R
import vegabobo.dsusideloader.ui.components.CustomBottomSheet
import vegabobo.dsusideloader.ui.components.buttons.ErrorButton
import vegabobo.dsusideloader.ui.components.buttons.PrimaryButton
import vegabobo.dsusideloader.ui.components.buttons.SecondaryButton
import vegabobo.dsusideloader.ui.screen.home.PendingBatchReplace
import vegabobo.dsusideloader.ui.screen.home.PendingMultiImageItem
import vegabobo.dsusideloader.ui.screen.home.PendingMultiInstall
import vegabobo.dsusideloader.ui.screen.home.PendingRebuildUserdata
import vegabobo.dsusideloader.ui.screen.home.PendingReplacePartition
import vegabobo.dsusideloader.util.DsuSafetyHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplacePartitionSheet(
    pending: PendingReplacePartition,
    onClickConfirm: (partName: String) -> Unit,
    onClickCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var editedName by remember(pending.partName) {
        mutableStateOf(pending.partName.removeSuffix("_gsi"))
    }
    val displayTarget = if (pending.canEditPartName) {
        val clean = editedName.trim().lowercase()
        if (clean.endsWith("_gsi")) clean else "${clean}_gsi"
    } else {
        pending.partName
    }
    val validName = displayTarget.isNotBlank() &&
        displayTarget != "userdata_gsi" &&
        displayTarget != "_gsi" &&
        !displayTarget.contains("/")

    CustomBottomSheet(
        title = stringResource(id = R.string.replace_partition_question, displayTarget),
        icon = Icons.Outlined.Build,
        onDismiss = onClickCancel,
    ) { hideSheet ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (pending.canEditPartName) {
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = editedName,
                    onValueChange = { editedName = it },
                    singleLine = true,
                    label = { Text("Partition name (e.g. odm, vendor, product)") },
                )
            }
            val summary = buildString {
                append("Slot: ${pending.slot}\n")
                append("File: ${pending.fileName}\n")
                append("Format: ${pending.imageType}${if (pending.isSparse) " (sparse -> raw)" else ""}\n")
                if (pending.currentSizeBytes > 0L) {
                    append("Current: ${DsuSafetyHelper.formatBytes(pending.currentSizeBytes)}\n")
                } else {
                    append("Current: (new partition)\n")
                }
                append("New Size: ${DsuSafetyHelper.formatBytes(pending.newRawSizeBytes)}\n")
                append("Free /data: ${DsuSafetyHelper.formatBytes(pending.availDataBytes)}\n")
                append("Safe Mode: gsid IImageService + dm-linear (userdata_gsi & Main OS /data preserved)")
            }
            Text(
                text = summary,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.padding(top = 4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, alignment = Alignment.End),
            ) {
                SecondaryButton(
                    text = stringResource(id = R.string.cancel),
                    onClick = { scope.launch { hideSheet(); onClickCancel() } },
                )
                PrimaryButton(
                    text = stringResource(id = R.string.proceed),
                    isEnabled = validName,
                    onClick = { scope.launch { hideSheet(); onClickConfirm(displayTarget) } },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RebuildUserdataSheet(
    pending: PendingRebuildUserdata,
    onClickConfirm: (sizeBytes: Long) -> Unit,
    onClickCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val defaultGb = if (pending.currentSizeBytes > 0L) {
        maxOf(1L, pending.currentSizeBytes / (1024L * 1024L * 1024L)).toString()
    } else {
        "8"
    }
    var customGb by remember(pending.currentSizeBytes) { mutableStateOf(defaultGb) }
    var useCurrentExact by remember { mutableStateOf(pending.currentSizeBytes > 0L) }

    val targetBytes = if (useCurrentExact && pending.currentSizeBytes > 0L) {
        pending.currentSizeBytes
    } else {
        val gb = customGb.toLongOrNull() ?: 0L
        gb * 1024L * 1024L * 1024L
    }

    CustomBottomSheet(
        title = stringResource(id = R.string.rebuild_userdata_question),
        icon = Icons.Outlined.Restore,
        onDismiss = onClickCancel,
    ) { hideSheet ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(
                    id = R.string.rebuild_userdata_warning,
                    pending.otherPartitionsText.ifEmpty { "none" },
                ),
                fontSize = 13.sp,
                lineHeight = 17.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (pending.currentSizeBytes > 0L) {
                    FilterChip(
                        selected = useCurrentExact,
                        onClick = { useCurrentExact = true },
                        label = {
                            Text(
                                "${stringResource(id = R.string.userdata_keep_size)} (${DsuSafetyHelper.formatBytes(pending.currentSizeBytes)})",
                            )
                        },
                    )
                }
                for (gb in listOf(2, 4, 8, 16)) {
                    FilterChip(
                        selected = !useCurrentExact && customGb == gb.toString(),
                        onClick = {
                            useCurrentExact = false
                            customGb = gb.toString()
                        },
                        label = { Text("$gb GB") },
                    )
                }
            }
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = customGb,
                onValueChange = { input ->
                    useCurrentExact = false
                    customGb = input.filter { it.isDigit() }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text("Custom size (GB)") },
            )
            Text(
                text = "Target userdata_gsi: ${DsuSafetyHelper.formatBytes(targetBytes)} | Free /data: ${DsuSafetyHelper.formatBytes(pending.availDataBytes)}",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, alignment = Alignment.End),
            ) {
                SecondaryButton(
                    text = stringResource(id = R.string.cancel),
                    onClick = { scope.launch { hideSheet(); onClickCancel() } },
                )
                ErrorButton(
                    text = stringResource(id = R.string.rebuild_userdata),
                    isEnabled = targetBytes >= 256L * 1024L * 1024L,
                    onClick = { scope.launch { hideSheet(); onClickConfirm(targetBytes) } },
                )
            }
        }
    }
}

private val FORBIDDEN_BASE_PARTITIONS = setOf(
    "vbmeta",
    "boot",
    "userdata",
    "dtbo",
    "super_empty",
    "system_other",
    "scratch",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MultiImageQueueRow(
    fileName: String,
    partValue: String,
    subtitle: String,
    badgeText: String?,
    badgeIsAdd: Boolean,
    canRemove: Boolean,
    onPartChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = fileName,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1F),
            )
            if (badgeText != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (badgeIsAdd) {
                                Color(0xFF1B5E20).copy(alpha = 0.22f)
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badgeText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (badgeIsAdd) Color(0xFF66BB6A) else MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (canRemove) {
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Remove",
                    )
                }
            }
        }
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = partValue,
            onValueChange = onPartChange,
            singleLine = true,
            label = { Text("Target partition") },
        )
        Text(
            text = subtitle,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiInstallQueueSheet(
    pending: PendingMultiInstall,
    userdataBytes: Long,
    onClickConfirm: (List<PendingMultiImageItem>) -> Unit,
    onClickCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val queue = remember(pending) {
        mutableStateListOf<PendingMultiImageItem>().apply { addAll(pending.items) }
    }

    val normalizedNames = queue.map { item ->
        item.partName.trim().lowercase().removeSuffix("_gsi")
    }
    val hasInvalidName = normalizedNames.any { name ->
        name.isBlank() || name.contains("/") || name.contains("..") || FORBIDDEN_BASE_PARTITIONS.contains(name)
    }
    val hasDuplicates = normalizedNames.toSet().size != normalizedNames.size
    val hasSystem = normalizedNames.contains("system")
    val totalImagesBytes = queue.sumOf { it.rawSizeBytes }
    val safetyRequired = totalImagesBytes + maxOf(0L, userdataBytes) + 1024L * 1024L * 1024L
    val hasEnoughSpace = pending.availDataBytes >= safetyRequired

    val errorReason = when {
        queue.isEmpty() -> "No images in install queue"
        hasInvalidName -> "Invalid or forbidden partition name (boot/vbmeta/userdata/dtbo not allowed)"
        hasDuplicates -> "Duplicate target partition names in queue"
        !hasSystem -> "system partition is required for a fresh DSU install"
        !hasEnoughSpace -> "Insufficient free /data space (need ${DsuSafetyHelper.formatBytes(safetyRequired)} incl. 1 GiB safety headroom)"
        else -> null
    }

    CustomBottomSheet(
        title = stringResource(id = R.string.multi_install_question, queue.size),
        icon = Icons.Outlined.InstallMobile,
        onDismiss = onClickCancel,
    ) { hideSheet ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                queue.forEachIndexed { idx, item ->
                    MultiImageQueueRow(
                        fileName = item.fileName,
                        partValue = item.partName,
                        subtitle = "${item.imageType}${if (item.isSparse) " (sparse)" else ""} • ${DsuSafetyHelper.formatBytes(item.rawSizeBytes)}",
                        badgeText = null,
                        badgeIsAdd = false,
                        canRemove = queue.size > 1,
                        onPartChange = { newVal ->
                            queue[idx] = item.copy(partName = newVal)
                        },
                        onRemove = { queue.removeAt(idx) },
                    )
                }
            }
            Text(
                text = "Images: ${DsuSafetyHelper.formatBytes(totalImagesBytes)} | Userdata: ${DsuSafetyHelper.formatBytes(userdataBytes)}\nFree /data: ${DsuSafetyHelper.formatBytes(pending.availDataBytes)} (1 GiB safety headroom)",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (errorReason != null) {
                Text(
                    text = errorReason,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, alignment = Alignment.End),
            ) {
                SecondaryButton(
                    text = stringResource(id = R.string.cancel),
                    onClick = { scope.launch { hideSheet(); onClickCancel() } },
                )
                PrimaryButton(
                    text = stringResource(id = R.string.proceed),
                    isEnabled = errorReason == null,
                    onClick = {
                        val finalItems = queue.mapIndexed { idx, it ->
                            it.copy(partName = normalizedNames[idx])
                        }
                        scope.launch { hideSheet(); onClickConfirm(finalItems) }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchReplaceSheet(
    pending: PendingBatchReplace,
    existingSizes: Map<String, Long>,
    onClickConfirm: (List<PendingMultiImageItem>) -> Unit,
    onClickCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val queue = remember(pending) {
        mutableStateListOf<PendingMultiImageItem>().apply { addAll(pending.items) }
    }

    val normalizedGsiNames = queue.map { item ->
        val clean = item.partName.trim().lowercase()
        if (clean.endsWith("_gsi")) clean else "${clean}_gsi"
    }
    val hasInvalidName = normalizedGsiNames.any { name ->
        val base = name.removeSuffix("_gsi")
        base.isBlank() || name.contains("/") || name.contains("..") ||
            name == "userdata_gsi" || FORBIDDEN_BASE_PARTITIONS.contains(base)
    }
    val hasDuplicates = normalizedGsiNames.toSet().size != normalizedGsiNames.size

    var runningDelta = 0L
    var peakExtra = 0L
    var netDelta = 0L
    queue.forEachIndexed { idx, item ->
        val gsiName = normalizedGsiNames[idx]
        val curSize = existingSizes[gsiName] ?: 0L
        val d = item.rawSizeBytes - curSize
        netDelta += d
        runningDelta += d
        if (runningDelta > peakExtra) peakExtra = runningDelta
    }
    val safetyRequired = maxOf(0L, peakExtra) + 1024L * 1024L * 1024L
    val hasEnoughSpace = pending.availDataBytes >= safetyRequired

    val errorReason = when {
        queue.isEmpty() -> "No images in batch queue"
        hasInvalidName -> "Invalid or forbidden partition name (userdata_gsi/boot/vbmeta not allowed)"
        hasDuplicates -> "Duplicate target partitions in batch"
        !hasEnoughSpace -> "Insufficient /data space (need ${DsuSafetyHelper.formatBytes(safetyRequired)} incl. 1 GiB headroom)"
        else -> null
    }

    CustomBottomSheet(
        title = stringResource(id = R.string.batch_replace_question, queue.size),
        icon = Icons.Outlined.Build,
        onDismiss = onClickCancel,
    ) { hideSheet ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                queue.forEachIndexed { idx, item ->
                    val gsiName = normalizedGsiNames[idx]
                    val curSize = existingSizes[gsiName] ?: 0L
                    val isNew = !existingSizes.containsKey(gsiName)
                    val sizeLine = buildString {
                        append("${item.imageType}${if (item.isSparse) " (sparse)" else ""} • ${DsuSafetyHelper.formatBytes(item.rawSizeBytes)}")
                        if (!isNew) {
                            append(" (was ${DsuSafetyHelper.formatBytes(curSize)})")
                        }
                    }
                    MultiImageQueueRow(
                        fileName = "${item.fileName} -> $gsiName",
                        partValue = item.partName.removeSuffix("_gsi"),
                        subtitle = sizeLine,
                        badgeText = if (isNew) "ADD NEW" else "REPLACE",
                        badgeIsAdd = isNew,
                        canRemove = queue.size > 1,
                        onPartChange = { newVal ->
                            queue[idx] = item.copy(partName = newVal)
                        },
                        onRemove = { queue.removeAt(idx) },
                    )
                }
            }
            val deltaSign = if (netDelta >= 0) "+" else "-"
            val absDelta = kotlin.math.abs(netDelta)
            Text(
                text = "Slot: ${pending.slot} | Net delta: $deltaSign${DsuSafetyHelper.formatBytes(absDelta)} | Free /data: ${DsuSafetyHelper.formatBytes(pending.availDataBytes)}\nAtomic disable-before-write + 1 GiB headroom | userdata_gsi preserved",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (errorReason != null) {
                Text(
                    text = errorReason,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, alignment = Alignment.End),
            ) {
                SecondaryButton(
                    text = stringResource(id = R.string.cancel),
                    onClick = { scope.launch { hideSheet(); onClickCancel() } },
                )
                PrimaryButton(
                    text = stringResource(id = R.string.proceed),
                    isEnabled = errorReason == null,
                    onClick = {
                        val finalItems = queue.mapIndexed { idx, it ->
                            it.copy(
                                partName = normalizedGsiNames[idx],
                                currentSizeBytes = existingSizes[normalizedGsiNames[idx]] ?: 0L,
                                isNewPartition = !existingSizes.containsKey(normalizedGsiNames[idx]),
                            )
                        }
                        scope.launch { hideSheet(); onClickConfirm(finalItems) }
                    },
                )
            }
        }
    }
}
