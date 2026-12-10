package vegabobo.dsusideloader.ui.cards

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Divider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vegabobo.dsusideloader.R
import vegabobo.dsusideloader.ui.components.CardBox
import vegabobo.dsusideloader.ui.components.buttons.ErrorButton
import vegabobo.dsusideloader.ui.components.buttons.PrimaryButton
import vegabobo.dsusideloader.ui.components.buttons.SecondaryButton
import vegabobo.dsusideloader.ui.screen.home.PartitionOpState
import vegabobo.dsusideloader.ui.util.launcherAcResult
import vegabobo.dsusideloader.ui.util.launcherMultipleAcResult
import vegabobo.dsusideloader.util.DsuInspectionResult
import vegabobo.dsusideloader.util.DsuSafetyHelper

@Composable
fun DsuTesterCard(
    inspection: DsuInspectionResult,
    partitionOp: PartitionOpState,
    onClickRefresh: () -> Unit,
    onClickViewLogs: () -> Unit,
    onClickForceWipe: () -> Unit,
    onClickRebootToMainOS: () -> Unit,
    onClickWipeAndRebootMain: () -> Unit,
    onPickImageForPartition: (targetPartGsi: String?, uri: Uri) -> Unit,
    onPickBatchImages: (List<Uri>) -> Unit = {},
    onClickRebuildUserdata: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingPickTarget by remember { mutableStateOf<String?>(null) }
    val imgPickerLauncher = launcherAcResult { uri ->
        onPickImageForPartition(pendingPickTarget, uri)
    }
    val batchPickerLauncher = launcherMultipleAcResult { uris ->
        onPickBatchImages(uris)
    }

    fun launchImgPicker(target: String?) {
        pendingPickTarget = target
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        imgPickerLauncher.launch(intent)
    }

    val (bannerText, bannerBg, bannerFg) = when {
        inspection.isInUse && inspection.isRunningDataIsolated -> Triple(
            stringResource(id = R.string.dsu_status_running_safe),
            Color(0xFF1B5E20).copy(alpha = 0.20f),
            Color(0xFF66BB6A),
        )
        inspection.isInUse && !inspection.isRunningDataIsolated -> Triple(
            stringResource(id = R.string.dsu_status_running_danger),
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        inspection.isInstalled && inspection.isSafeToBoot -> Triple(
            stringResource(id = R.string.dsu_status_safe),
            Color(0xFF1B5E20).copy(alpha = 0.20f),
            Color(0xFF66BB6A),
        )
        inspection.isInstalled && !inspection.isSafeToBoot -> Triple(
            stringResource(id = R.string.dsu_status_danger),
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        else -> Triple(
            stringResource(id = R.string.dsu_status_none),
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    CardBox(
        modifier = modifier,
        cardTitle = stringResource(id = R.string.dsu_tester_title),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(bannerBg)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                text = bannerText,
                color = bannerFg,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
        }

        Spacer(modifier = Modifier.padding(top = 6.dp))

        val lpText = if (inspection.lpNames.isEmpty()) "(none)" else inspection.lpNames.joinToString(", ")
        val filesText = if (inspection.partitionFiles.isEmpty()) {
            "(none)"
        } else {
            inspection.partitionFiles.joinToString("\n") {
                "  • ${it.name} (${DsuSafetyHelper.formatBytes(it.sizeBytes)})"
            }
        }
        val details = buildString {
            append("slot: ${inspection.activeSlot.ifEmpty { "-" }} | status: ${inspection.installStatus.ifEmpty { "-" }}\n")
            append("enabled: ${inspection.isEnabled} | one_shot: ${inspection.oneShotBoot} | data_dev: ${inspection.dataBlockDev.ifEmpty { "-" }}\n")
            append("lp_names: $lpText\n")
            append("files:\n$filesText")
        }
        Text(
            text = details,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (inspection.isInstalled && !inspection.isInUse && inspection.managedPartitions.isNotEmpty()) {
            Spacer(modifier = Modifier.padding(top = 8.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.padding(top = 8.dp))
            Text(
                text = stringResource(id = R.string.partition_manager_title),
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
            Spacer(modifier = Modifier.padding(top = 4.dp))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (part in inspection.managedPartitions) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1F)) {
                            Text(
                                text = part.name,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = "${DsuSafetyHelper.formatBytes(part.sizeBytes)} • ${if (part.isUserdata) "rw (DSU /data)" else "ro"}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (part.isUserdata) {
                            ErrorButton(
                                text = stringResource(id = R.string.rebuild_userdata),
                                isEnabled = !partitionOp.isRunning,
                                onClick = onClickRebuildUserdata,
                            )
                        } else {
                            SecondaryButton(
                                text = stringResource(id = R.string.replace_part),
                                isEnabled = !partitionOp.isRunning,
                                onClick = { launchImgPicker(part.name) },
                            )
                        }
                    }
                }
                SecondaryButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(id = R.string.add_partition),
                    isEnabled = !partitionOp.isRunning,
                    onClick = { launchImgPicker(null) },
                )
                SecondaryButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(id = R.string.batch_replace_add),
                    isEnabled = !partitionOp.isRunning,
                    onClick = {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                        batchPickerLauncher.launch(intent)
                    },
                )
            }
        }

        if (partitionOp.isRunning) {
            Spacer(modifier = Modifier.padding(top = 8.dp))
            Text(
                text = "${partitionOp.statusText} (${(partitionOp.progress * 100).toInt()}%)",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.padding(top = 4.dp))
            LinearProgressIndicator(
                progress = partitionOp.progress.coerceIn(0F, 1F),
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (partitionOp.lastMessage.isNotEmpty()) {
            Spacer(modifier = Modifier.padding(top = 6.dp))
            Text(
                text = partitionOp.lastMessage,
                fontSize = 12.sp,
                color = if (partitionOp.isError) MaterialTheme.colorScheme.error else Color(0xFF66BB6A),
            )
        }

        Spacer(modifier = Modifier.padding(top = 6.dp))

        val externalStickyWarning = inspection.isEnabled && !inspection.oneShotBoot
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (externalStickyWarning) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        Color(0xFF1B5E20).copy(alpha = 0.16f)
                    },
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1F)) {
                Text(
                    text = stringResource(id = R.string.one_shot_boot_title),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = if (externalStickyWarning) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    text = stringResource(id = R.string.one_shot_boot_desc),
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = if (externalStickyWarning) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (externalStickyWarning) {
                            MaterialTheme.colorScheme.error
                        } else {
                            Color(0xFF2E7D32)
                        },
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = if (externalStickyWarning) "STICKY DETECTED" else "ENFORCED",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
        }

        Spacer(modifier = Modifier.padding(top = 6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SecondaryButton(
                modifier = Modifier.weight(1F),
                text = stringResource(id = R.string.refresh),
                onClick = onClickRefresh,
            )
            SecondaryButton(
                modifier = Modifier.weight(1F),
                text = stringResource(id = R.string.dsu_logs),
                onClick = onClickViewLogs,
            )
            if (!inspection.isInUse && (inspection.isInstalled || inspection.lpNames.isNotEmpty() || inspection.partitionFiles.isNotEmpty())) {
                ErrorButton(
                    modifier = Modifier.weight(1F),
                    text = stringResource(id = R.string.force_wipe_dsu),
                    onClick = onClickForceWipe,
                )
            }
        }

        if (inspection.isInUse) {
            Spacer(modifier = Modifier.padding(top = 6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrimaryButton(
                    modifier = Modifier.weight(1F),
                    text = stringResource(id = R.string.reboot_main_os),
                    onClick = onClickRebootToMainOS,
                )
                ErrorButton(
                    modifier = Modifier.weight(1F),
                    text = stringResource(id = R.string.wipe_and_reboot_main),
                    onClick = onClickWipeAndRebootMain,
                )
            }
        }
    }
}
