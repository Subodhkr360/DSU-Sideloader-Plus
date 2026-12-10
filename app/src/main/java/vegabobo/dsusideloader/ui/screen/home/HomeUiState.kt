package vegabobo.dsusideloader.ui.screen.home

import android.net.Uri
import vegabobo.dsusideloader.preparation.InstallationStep
import vegabobo.dsusideloader.util.DsuInspectionResult

data class InstallationCardState(
    val installationStep: InstallationStep = InstallationStep.NOT_INSTALLING,
    val isTextFieldEnabled: Boolean = true,
    val isInstallable: Boolean = false,
    val isError: Boolean = false,
    val text: String = "",
    val errorText: String = "",
    val isProgressBarIndeterminate: Boolean = false,
    val installationProgress: Float = 0F,
    val currentPartitionText: String = "",
)

data class UserDataCardState(
    val isSelected: Boolean = false,
    val isError: Boolean = false,
    val text: String = "",
    val maximumAllowed: Int = 0,
)

data class ImageSizeCardState(
    val isSelected: Boolean = false,
    val text: String = "",
)

enum class AdditionalCardState {
    NONE,
    SETUP_STORAGE,
    UNAVAIABLE_STORAGE,
    NO_DYNAMIC_PARTITIONS,
    MISSING_READ_LOGS_PERMISSION,
    GRANTING_READ_LOGS_PERMISSION,
    BOOTLOADER_UNLOCKED_WARNING,
}

enum class SheetDisplayState {
    NONE,
    IMAGESIZE_WARNING,
    CONFIRM_INSTALLATION,
    CANCEL_INSTALLATION,
    DISCARD_DSU,
    VIEW_LOGS,
    REPLACE_PARTITION,
    REBUILD_USERDATA,
    MULTI_INSTALL_QUEUE,
    BATCH_REPLACE,
}

data class PartitionOpState(
    val isRunning: Boolean = false,
    val progress: Float = 0F,
    val statusText: String = "",
    val lastMessage: String = "",
    val isError: Boolean = false,
)

data class PendingReplacePartition(
    val slot: String = "dsu",
    val partName: String = "",
    val canEditPartName: Boolean = false,
    val currentSizeBytes: Long = 0L,
    val newRawSizeBytes: Long = 0L,
    val isSparse: Boolean = false,
    val imageType: String = "",
    val fileName: String = "",
    val uri: Uri = Uri.EMPTY,
    val availDataBytes: Long = 0L,
)

data class PendingRebuildUserdata(
    val slot: String = "dsu",
    val currentSizeBytes: Long = 0L,
    val availDataBytes: Long = 0L,
    val otherPartitionsText: String = "",
)

data class PendingMultiImageItem(
    val uri: Uri = Uri.EMPTY,
    val fileName: String = "",
    val partName: String = "",
    val rawSizeBytes: Long = 0L,
    val isSparse: Boolean = false,
    val imageType: String = "",
    val currentSizeBytes: Long = 0L,
    val isNewPartition: Boolean = false,
)

data class PendingMultiInstall(
    val items: List<PendingMultiImageItem> = emptyList(),
    val availDataBytes: Long = 0L,
)

data class PendingBatchReplace(
    val slot: String = "dsu",
    val items: List<PendingMultiImageItem> = emptyList(),
    val availDataBytes: Long = 0L,
)

data class HomeUiState(
    val installationCard: InstallationCardState = InstallationCardState(),
    val userDataCard: UserDataCardState = UserDataCardState(),
    val imageSizeCard: ImageSizeCardState = ImageSizeCardState(),
    val additionalCard: AdditionalCardState = AdditionalCardState.NONE,
    val sheetDisplay: SheetDisplayState = SheetDisplayState.NONE,
    val installationLogs: String = "",
    val passedInitialChecks: Boolean = false,
    val shouldKeepScreenOn: Boolean = false,
    val dsuInspection: DsuInspectionResult = DsuInspectionResult(),
    val partitionOp: PartitionOpState = PartitionOpState(),
    val pendingReplace: PendingReplacePartition? = null,
    val pendingRebuild: PendingRebuildUserdata? = null,
    val pendingMultiInstall: PendingMultiInstall? = null,
    val pendingBatchReplace: PendingBatchReplace? = null,
) {
    fun isInstalling(): Boolean {
        return installationCard.installationStep != InstallationStep.NOT_INSTALLING
    }
}
