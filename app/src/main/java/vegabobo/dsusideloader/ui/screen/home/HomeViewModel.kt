package vegabobo.dsusideloader.ui.screen.home

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.viewModelScope
import com.topjohnwu.superuser.Shell
import dagger.hilt.android.lifecycle.HiltViewModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import vegabobo.dsusideloader.BuildConfig
import vegabobo.dsusideloader.core.BaseViewModel
import vegabobo.dsusideloader.core.StorageManager
import vegabobo.dsusideloader.installer.adb.AdbInstallationHandler
import vegabobo.dsusideloader.installer.privileged.DsuInstallationHandler
import vegabobo.dsusideloader.installer.privileged.LogcatDiagnostic
import vegabobo.dsusideloader.installer.root.DSUInstaller
import vegabobo.dsusideloader.model.DSUConstants
import vegabobo.dsusideloader.model.DSUInstallationSource
import vegabobo.dsusideloader.model.ImagePartition
import vegabobo.dsusideloader.model.Session
import vegabobo.dsusideloader.preferences.AppPrefs
import vegabobo.dsusideloader.preparation.InstallationStep
import vegabobo.dsusideloader.preparation.Preparation
import vegabobo.dsusideloader.service.PrivilegedProvider
import vegabobo.dsusideloader.util.DevicePropUtils
import vegabobo.dsusideloader.util.DsuSafetyHelper
import vegabobo.dsusideloader.util.FilenameUtils
import vegabobo.dsusideloader.util.OperationMode
import vegabobo.dsusideloader.util.OperationModeUtils
import vegabobo.dsusideloader.util.StorageUtils

@HiltViewModel
class HomeViewModel @Inject constructor(
    val application: Application,
    override val dataStore: DataStore<Preferences>,
    private val storageManager: StorageManager,
    var session: Session,
) : BaseViewModel(dataStore) {

    private val tag = this.javaClass.simpleName

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    var checkDynamicPartitions = true
    var checkUnavaiableStorage = true
    var checkReadLogsPermission = true
    var disabledStorageCheck = false

    var installationJob: Job = Job()
    var logger: LogcatDiagnostic? = null

    private val allocPercentage = DevicePropUtils.getGsidBinaryAllowedPerc()
    val allocPercentageInt = String.format("%.0f", allocPercentage * 100).toInt()

    private val storageStats = StorageUtils.getAllocInfo(allocPercentage)
    private val hasAvailableStorage = storageStats.first
    private val maximumAllowedForAllocation = storageStats.second

    //
    // Helper methods used for controlling UI State
    //

    private fun updateAdditionalCardState(additionalCard: AdditionalCardState) =
        _uiState.update { it.copy(additionalCard = additionalCard) }

    private fun updateUserdataCard(update: (UserDataCardState) -> UserDataCardState) =
        _uiState.update { it.copy(userDataCard = update(it.userDataCard.copy())) }

    private fun updateInstallationCard(update: (InstallationCardState) -> InstallationCardState) =
        _uiState.update { it.copy(installationCard = update(it.installationCard.copy())) }

    private fun updateImageSizeCard(update: (ImageSizeCardState) -> ImageSizeCardState) =
        _uiState.update { it.copy(imageSizeCard = update(it.imageSizeCard.copy())) }

    private fun updateSheetState(sheetDisplay: SheetDisplayState) =
        _uiState.update { it.copy(sheetDisplay = sheetDisplay) }

    fun resetInstallationCard() {
        session.userSelection.selectedFolderImages = emptyList()
        _uiState.update {
            it.copy(
                installationCard = InstallationCardState(),
                sheetDisplay = SheetDisplayState.NONE,
            )
        }
    }

    fun dismissSheet() = updateSheetState(SheetDisplayState.NONE)

    //
    // Home startup and checks
    //

    init {
        refreshDsuStatus()
    }

    fun refreshDsuStatus() {
        if (!session.isRoot()) return
        PrivilegedProvider.run {
            val running = isInUse
            val installed = isInstalled
            val enabled = isEnabled
            val backing = if (installed) {
                runCatching { getDsuPartitions("") }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val inspection = DsuSafetyHelper.inspect(
                isInstalled = installed,
                isInUse = running,
                isEnabled = enabled,
                rawBackingPartitions = backing,
            )
            _uiState.update {
                it.copy(
                    dsuInspection = inspection,
                )
            }
            if (running) {
                updateInstallationCard { it.copy(installationStep = InstallationStep.DSU_ALREADY_RUNNING_DYN_OS) }
                return@run
            }
            if (installed) {
                if (!inspection.isSafeToBoot) {
                    updateInstallationCard {
                        it.copy(
                            installationStep = InstallationStep.ERROR_UNSAFE_USERDATA,
                            errorText = inspection.safetyFailureReason(),
                        )
                    }
                } else {
                    updateInstallationCard { it.copy(installationStep = InstallationStep.DSU_ALREADY_INSTALLED) }
                }
                return@run
            }
        }
    }

    fun initialChecks() {
        if (checkDynamicPartitions && !DevicePropUtils.hasDynamicPartitions()) {
            updateAdditionalCardState(AdditionalCardState.NO_DYNAMIC_PARTITIONS)
            return
        }

        if (checkUnavaiableStorage && !hasAvailableStorage) {
            updateAdditionalCardState(AdditionalCardState.UNAVAIABLE_STORAGE)
            return
        }

        viewModelScope.launch {
            val result = readStringPref(AppPrefs.SAF_PATH)
            if (!storageManager.arePermissionsGrantedToFolder(result)) {
                updateAdditionalCardState(AdditionalCardState.SETUP_STORAGE)
                return@launch
            }

            if (session.getOperationMode() == OperationMode.SHIZUKU && checkReadLogsPermission &&
                !OperationModeUtils.isReadLogsPermissionGranted(application)
            ) {
                _uiState.update { it.copy(passedInitialChecks = false) }
                updateAdditionalCardState(AdditionalCardState.MISSING_READ_LOGS_PERMISSION)
                return@launch
            }

            val seenUnlockedBootloaderWarning = readBoolPref(AppPrefs.BOOTLOADER_UNLOCKED_WARNING)
            if (!seenUnlockedBootloaderWarning) {
                _uiState.update { it.copy(passedInitialChecks = false) }
                updateAdditionalCardState(AdditionalCardState.BOOTLOADER_UNLOCKED_WARNING)
                return@launch
            }

            updateAdditionalCardState(AdditionalCardState.NONE)
            _uiState.update { it.copy(passedInitialChecks = true) }
        }
    }

    fun setupUserPreferences() {
        viewModelScope.launch {
            val shouldKeepScreenOn = readBoolPref(AppPrefs.KEEP_SCREEN_ON)
            Log.d(tag, "shouldKeepScreenOn: $shouldKeepScreenOn")
            _uiState.update { it.copy(shouldKeepScreenOn = shouldKeepScreenOn) }

            disabledStorageCheck = readBoolPref(AppPrefs.DISABLE_STORAGE_CHECK)
            Log.d(tag, "disabledStorageCheck: $shouldKeepScreenOn")
        }
    }

    fun overrideDynamicPartitionCheck() {
        checkDynamicPartitions = false
        Log.d(tag, "checkDynamicPartitions: $checkDynamicPartitions")
        initialChecks()
    }

    fun overrideUnavaiableStorage() {
        checkUnavaiableStorage = false
        Log.d(tag, "checkUnavaiableStorage: $checkUnavaiableStorage")
        initialChecks()
    }

    fun onClickBootloaderUnlockedWarning() {
        viewModelScope.launch {
            updateBoolPref(AppPrefs.BOOTLOADER_UNLOCKED_WARNING, true)
            initialChecks()
        }
    }

    //
    // Installation
    //

    fun obtainSelectedFilename(): String = session.userSelection.selectedFileName

    fun onClickCancel() {
        if (uiState.value.isInstalling()) {
            updateSheetState(SheetDisplayState.CANCEL_INSTALLATION)
        }
    }

    fun onClickInstall() {
        session.userSelection.setUserDataSize(uiState.value.userDataCard.text)
        session.userSelection.setImageSize(uiState.value.imageSizeCard.text)
        updateSheetState(SheetDisplayState.CONFIRM_INSTALLATION)
    }

    fun onConfirmInstallationSheet() {
        dismissSheet()
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        installationJob = Job()
        viewModelScope.launch(Dispatchers.IO + installationJob) {
            session.preferences.isUnmountSdCard = readBoolPref(AppPrefs.UMOUNT_SD)
            session.preferences.useBuiltinInstaller = readBoolPref(AppPrefs.USE_BUILTIN_INSTALLER)
            Preparation(
                storageManager = storageManager,
                session = session,
                job = installationJob,
                onStepUpdate = this@HomeViewModel::onStepUpdate,
                onPreparationProgressUpdate = this@HomeViewModel::onPreparationProgressUpdate,
                onCanceled = this@HomeViewModel::onClickCancelInstallationButton,
                onPreparationFinished = this@HomeViewModel::onPreparationFinished,
            ).invoke()
        }
    }

    private fun onPreparationFinished(dsuInstallation: DSUInstallationSource) {
        Log.d(tag, "DSU preparation finished, result: $dsuInstallation")
        session.dsuInstallation = dsuInstallation
        startInstallation()
    }

    private fun startInstallation() {
        Log.d(tag, "startInstallation(), session: \n$session")
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }

        if (session.getOperationMode() == OperationMode.ADB) {
            setupAdbInstallation()
            return
        }

        if ((session.preferences.useBuiltinInstaller || session.userSelection.selectedFolderImages.isNotEmpty()) &&
            session.isRoot()
        ) {
            startDSUInstallation()
            return
        }

        startPrivilegedInstallation()
    }

    private fun setupAdbInstallation() {
        AdbInstallationHandler(storageManager, session).generate { scriptPath ->
            Log.d(tag, "Installation script generated: $scriptPath")
            session.installationScriptPath = scriptPath
            resetInstallationCard()
            updateInstallationCard { it.copy(installationStep = InstallationStep.REQUIRES_ADB_CMD_TO_CONTINUE) }
        }
    }

    private fun startDSUInstallation() {
        DSUInstaller(
            application = application,
            userdataSize = session.userSelection.userSelectedUserdata,
            dsuInstallation = session.dsuInstallation,
            installationJob = installationJob,
            onInstallationError = this::onInstallationError,
            onInstallationProgressUpdate = this::onInstallationProgressUpdate,
            onCreatePartition = this::onCreatePartition,
            onInstallationStepUpdate = this::onStepUpdate,
            onInstallationSuccess = this::onRootInstallationSuccess,
        ).invoke()
    }

    private fun startPrivilegedInstallation() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.WAITING_USER_CONFIRMATION) }
        DsuInstallationHandler(session).startInstallation()
        if (session.isRoot() || OperationModeUtils.isReadLogsPermissionGranted(application)) {
            startLogging()
        } else {
            updateInstallationCard { it.copy(installationStep = InstallationStep.INSTALL_SUCCESS) }
        }
    }

    // Track and diagnose installation by reading logcat
    private fun startLogging() {
        if (logger == null) {
            logger = LogcatDiagnostic(
                onInstallationError = this::onInstallationError,
                onStepUpdate = this::onStepUpdate,
                onInstallationProgressUpdate = this::onInstallationProgressUpdate,
                onInstallationSuccess = this::onInstallationSuccess,
                onLogLineReceived = this::onLogLineReceived,
            )
        }
        viewModelScope.launch(Dispatchers.IO + installationJob) {
            logger!!.shouldLogEverything = readBoolPref(AppPrefs.FULL_LOGCAT_LOGGING)
            logger!!.startLogging(generateUsefulLogInfo())
        }
    }

    private fun generateUsefulLogInfo(): String {
        return "Device: ${Build.MODEL}\n" +
            "SDK: Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})\n" +
            "$session\n" +
            "Package: ${BuildConfig.APPLICATION_ID}\n" +
            "Version: ${BuildConfig.VERSION_NAME} - ${BuildConfig.VERSION_CODE} (${BuildConfig.BUILD_TYPE}})\n" +
            "checkDynamicPartitions: $checkDynamicPartitions\n" +
            "checkUnavaiableStorage: $checkUnavaiableStorage\n" +
            "checkReadLogsPermission: $checkReadLogsPermission\n" +
            "allocPercentage: $allocPercentage\n" +
            "hasAvailableStorage: $hasAvailableStorage\n" +
            "maximumAllowedForAllocation: $maximumAllowedForAllocation\n"
    }

    fun saveLogs(uriToSaveLogs: Uri) {
        Log.d(tag, "Writing logs to: $uriToSaveLogs")
        storageManager.writeStringToUri(uiState.value.installationLogs, uriToSaveLogs)
    }

    fun onClickCancelInstallationButton() {
        resetInstallationCard()
        if (session.getOperationMode() != OperationMode.ADB &&
            logger != null && logger!!.isLogging.get()
        ) {
            logger!!.destroy()
            // Since stopping installation requires MANAGE_DYNAMIC_SYSTEM
            // then, we stop installation using other way, not so polite, but works :)))
            PrivilegedProvider.run { forceStopPackage("com.android.dynsystem") }
        }

        if (installationJob.isActive) {
            installationJob.cancel()
        }
        session.dsuInstallation = DSUInstallationSource()
    }

    //
    // Installation Card actions
    //

    fun onClickRebootToDynOS() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        PrivilegedProvider.run {
            val backing = if (isInstalled) {
                runCatching { getDsuPartitions("") }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val inspection = DsuSafetyHelper.inspect(
                isInstalled = isInstalled,
                isInUse = isInUse,
                isEnabled = isEnabled,
                rawBackingPartitions = backing,
            )
            _uiState.update { it.copy(dsuInspection = inspection) }
            if (!inspection.isSafeToBoot) {
                Log.e(tag, "BLOCKED DSU reboot: ${inspection.safetyFailureReason()}")
                updateInstallationCard {
                    it.copy(
                        installationStep = InstallationStep.ERROR_UNSAFE_USERDATA,
                        errorText = inspection.safetyFailureReason(),
                    )
                }
                return@run
            }
            setEnable(true)
            Shell.cmd("reboot").exec()
        }
    }

    fun onClickRebootToMainOS() {
        if (!session.isRoot()) return
        PrivilegedProvider.run {
            setEnable(false)
            Shell.cmd("gsi_tool disable 2>/dev/null || true", "reboot").exec()
        }
    }

    fun onClickWipeDsuAndRebootToMainOS() {
        if (!session.isRoot()) return
        PrivilegedProvider.run {
            remove()
            DsuSafetyHelper.forceCleanupResidualDsu()
            Shell.cmd("reboot").exec()
        }
    }

    fun onClickForceWipeDsu() {
        if (!session.isRoot()) return
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        PrivilegedProvider.run {
            remove()
            DsuSafetyHelper.forceCleanupResidualDsu()
            forceStopPackage("com.android.dynsystem")
            val inspection = DsuSafetyHelper.inspect(
                isInstalled = isInstalled,
                isInUse = isInUse,
                isEnabled = isEnabled,
            )
            _uiState.update { it.copy(dsuInspection = inspection) }
            dismissSheet()
            resetInstallationCard()
        }
    }

    fun onClickViewLiveDsuLogs() {
        if (!session.isRoot()) return
        viewModelScope.launch(Dispatchers.IO) {
            val out = Shell.cmd(
                "echo '=== /metadata/gsi/dsu ==='",
                "ls -la /metadata/gsi/dsu 2>&1",
                "for f in /metadata/gsi/dsu/active /metadata/gsi/dsu/install_status /metadata/gsi/dsu/lp_names; do [ -f \"\$f\" ] && echo \"--- \$f ---\" && cat \"\$f\"; done",
                "echo '=== /data/gsi/dsu ==='",
                "ls -lhR /data/gsi/dsu 2>&1",
                "echo '=== gsid & DynamicSystem logcat ==='",
                "logcat -d -t 250 -v time gsid:* DynamicSystemService:* DynamicSystemInstallationService:* *:S 2>&1",
                "echo '=== dmesg gsi/dsu/userdata ==='",
                "dmesg | grep -iE 'gsi|dsu|userdata|KeyStorage' | tail -n 60 2>&1",
            ).exec().out.joinToString("\n")
            _uiState.update {
                it.copy(
                    installationLogs = out,
                    sheetDisplay = SheetDisplayState.VIEW_LOGS,
                )
            }
        }
    }

    fun onClickDiscardGsiAndStartInstallation() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        PrivilegedProvider.run {
            remove()
            forceStopPackage("com.android.dynsystem")
            startDSUInstallation()
        }
    }

    fun onClickDiscardGsi() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        PrivilegedProvider.run {
            remove()
            DsuSafetyHelper.forceCleanupResidualDsu()
            forceStopPackage("com.android.dynsystem")
            val inspection = DsuSafetyHelper.inspect(
                isInstalled = isInstalled,
                isInUse = isInUse,
                isEnabled = isEnabled,
            )
            _uiState.update { it.copy(dsuInspection = inspection) }
            dismissSheet()
            resetInstallationCard()
        }
    }

    //
    // Live DSU Partition Manager (Phase 3)
    //

    private data class ParsedImgMeta(
        val fileName: String,
        val rawSizeBytes: Long,
        val isSparse: Boolean,
        val imageType: String,
    )

    private fun parseImageHeader(uri: Uri): Result<ParsedImgMeta> {
        val filename = FilenameUtils.queryName(application.contentResolver, uri)
        val hdr = ByteArray(2048)
        var bytesRead = 0
        runCatching {
            application.contentResolver.openInputStream(uri)?.use { stream ->
                while (bytesRead < hdr.size) {
                    val n = stream.read(hdr, bytesRead, hdr.size - bytesRead)
                    if (n <= 0) break
                    bytesRead += n
                }
            }
        }
        if (bytesRead < 1100) {
            return Result.failure(
                IllegalArgumentException("File $filename is too small or unreadable ($bytesRead B)"),
            )
        }
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val sparseMagic = bb.getInt(0)
        var isSparse = false
        var rawSize = -1L
        var imageType = ""

        if (sparseMagic == -305725638) { // 0xed26ff3a
            val blkSz = bb.getInt(12).toLong() and 0xffffffffL
            val totalBlks = bb.getInt(16).toLong() and 0xffffffffL
            rawSize = blkSz * totalBlks
            isSparse = true
            imageType = "Android Sparse"
        } else {
            val erofsMagic = bb.getInt(1024)
            val ext4Magic = bb.getShort(1080).toInt() and 0xffff
            if (erofsMagic == -520756766) { // 0xe0f5e1e2
                imageType = "EROFS (raw)"
            } else if (ext4Magic == 0xef53) {
                imageType = "EXT4 (raw)"
            }
            if (imageType.isNotEmpty()) {
                rawSize = runCatching {
                    application.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                }.getOrNull() ?: DocumentFile.fromSingleUri(application, uri)?.length() ?: -1L
            }
        }

        if (imageType.isEmpty() || rawSize <= 0L || rawSize % 4096L != 0L) {
            return Result.failure(
                IllegalArgumentException("Unsupported image $filename (need valid EROFS, EXT4, or Sparse .img)"),
            )
        }
        return Result.success(ParsedImgMeta(filename, rawSize, isSparse, imageType))
    }

    private fun inferPartitionBaseName(filename: String): String {
        val rawBase = filename.substringBeforeLast(".").lowercase().removeSuffix("_gsi")
        val knownPartitions = listOf(
            "system_dlkm",
            "vendor_dlkm",
            "odm_dlkm",
            "system_ext",
            "my_manifest",
            "my_bigball",
            "my_preload",
            "my_company",
            "my_carrier",
            "my_product",
            "my_region",
            "my_heytap",
            "my_stock",
            "product",
            "system",
            "vendor",
            "optics",
            "prism",
            "odm",
        )
        for (known in knownPartitions) {
            if (rawBase == known ||
                rawBase.endsWith("_$known") ||
                rawBase.endsWith("-$known") ||
                rawBase.startsWith("${known}_") ||
                rawBase.startsWith("$known-") ||
                rawBase.contains("_${known}_") ||
                rawBase.contains("-$known-")
            ) {
                return known
            }
        }
        return rawBase.replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifEmpty { rawBase }
    }

    private fun prioritySortKey(partName: String): Int {
        val base = partName.removeSuffix("_gsi").lowercase()
        val priorityOrder = listOf("system", "system_ext", "product", "vendor", "vendor_dlkm", "odm", "odm_dlkm")
        val idx = priorityOrder.indexOf(base)
        return if (idx >= 0) idx else priorityOrder.size
    }

    fun onPickReplacementImage(targetPartGsi: String?, uri: Uri) {
        if (!session.isRoot() || uiState.value.partitionOp.isRunning) return
        viewModelScope.launch(Dispatchers.IO) {
            val parsed = parseImageHeader(uri).getOrElse { err ->
                _uiState.update {
                    it.copy(
                        partitionOp = PartitionOpState(
                            isError = true,
                            lastMessage = err.message ?: "Unsupported image",
                        ),
                    )
                }
                return@launch
            }

            val insp = uiState.value.dsuInspection
            val slot = insp.activeSlot.ifEmpty { "dsu" }
            val guessed = inferPartitionBaseName(parsed.fileName)
            val normPart = targetPartGsi ?: "${guessed}_gsi"
            val existingSize = insp.managedPartitions
                .firstOrNull { it.name == normPart }
                ?.sizeBytes ?: 0L
            val availBytes = StatFs("/data").availableBytes

            _uiState.update {
                it.copy(
                    pendingReplace = PendingReplacePartition(
                        slot = slot,
                        partName = normPart,
                        canEditPartName = targetPartGsi == null,
                        currentSizeBytes = existingSize,
                        newRawSizeBytes = parsed.rawSizeBytes,
                        isSparse = parsed.isSparse,
                        imageType = parsed.imageType,
                        fileName = parsed.fileName,
                        uri = uri,
                        availDataBytes = availBytes,
                    ),
                    sheetDisplay = SheetDisplayState.REPLACE_PARTITION,
                )
            }
        }
    }

    fun onPickBatchReplacementImages(uris: List<Uri>) {
        if (!session.isRoot() || uiState.value.partitionOp.isRunning || uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val insp = uiState.value.dsuInspection
            val slot = insp.activeSlot.ifEmpty { "dsu" }
            val existingMap = insp.managedPartitions.associate { it.name to it.sizeBytes }
            val items = mutableListOf<PendingMultiImageItem>()
            for (uri in uris) {
                val parsed = parseImageHeader(uri).getOrElse { err ->
                    _uiState.update {
                        it.copy(
                            partitionOp = PartitionOpState(
                                isError = true,
                                lastMessage = err.message ?: "Invalid image in batch",
                            ),
                        )
                    }
                    return@launch
                }
                val base = inferPartitionBaseName(parsed.fileName)
                val gsiName = "${base}_gsi"
                items.add(
                    PendingMultiImageItem(
                        uri = uri,
                        fileName = parsed.fileName,
                        partName = gsiName,
                        rawSizeBytes = parsed.rawSizeBytes,
                        isSparse = parsed.isSparse,
                        imageType = parsed.imageType,
                        currentSizeBytes = existingMap[gsiName] ?: 0L,
                        isNewPartition = !existingMap.containsKey(gsiName),
                    ),
                )
            }
            val availBytes = StatFs("/data").availableBytes
            _uiState.update {
                it.copy(
                    pendingBatchReplace = PendingBatchReplace(
                        slot = slot,
                        items = items.sortedBy { item -> prioritySortKey(item.partName) },
                        availDataBytes = availBytes,
                    ),
                    sheetDisplay = SheetDisplayState.BATCH_REPLACE,
                )
            }
        }
    }

    fun onConfirmBatchReplace(items: List<PendingMultiImageItem>) {
        val pending = uiState.value.pendingBatchReplace ?: return
        if (items.isEmpty()) return
        _uiState.update {
            it.copy(
                sheetDisplay = SheetDisplayState.NONE,
                pendingBatchReplace = null,
                partitionOp = PartitionOpState(
                    isRunning = true,
                    statusText = "Preparing batch (${items.size} partitions)…",
                    progress = 0F,
                ),
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val pollJob = launch {
                while (isActive) {
                    delay(250)
                    val status = runCatching {
                        PrivilegedProvider.getService().partitionOpStatus
                    }.getOrNull().orEmpty()
                    val parts = status.split('|', limit = 3)
                    if (parts.size == 3) {
                        val done = parts[0].toLongOrNull() ?: 0L
                        val total = parts[1].toLongOrNull() ?: 0L
                        val prog = if (total > 0L) (done.toFloat() / total.toFloat()) else 0F
                        _uiState.update { st ->
                            st.copy(
                                partitionOp = st.partitionOp.copy(
                                    progress = prog.coerceIn(0F, 1F),
                                    statusText = parts[2].ifEmpty { "Working…" },
                                ),
                            )
                        }
                    }
                }
            }
            val openedPfds = mutableListOf<ParcelFileDescriptor>()
            val result = try {
                for (item in items) {
                    val pfd = application.contentResolver.openFileDescriptor(item.uri, "r")
                        ?: throw IllegalStateException("Unable to open ${item.fileName}")
                    openedPfds.add(pfd)
                }
                PrivilegedProvider.getService().replaceDsuPartitionsBatch(
                    pending.slot,
                    items.map { it.partName }.toTypedArray(),
                    openedPfds.toTypedArray(),
                    items.map { it.rawSizeBytes }.toLongArray(),
                    items.map { it.isSparse }.toBooleanArray(),
                )
            } catch (e: Exception) {
                "Error: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                pollJob.cancel()
                openedPfds.forEach { pfd -> runCatching { pfd.close() } }
            }

            refreshDsuStatus()
            val ok = result == "OK"
            val summaryNames = items.joinToString(", ") { it.partName }
            _uiState.update { st ->
                st.copy(
                    partitionOp = PartitionOpState(
                        isRunning = false,
                        isError = !ok,
                        lastMessage = if (ok) {
                            "Batch complete (${items.size}): $summaryNames; userdata_gsi preserved."
                        } else {
                            result
                        },
                    ),
                )
            }
        }
    }

    fun onConfirmReplacePartition(finalPartName: String) {
        val pending = uiState.value.pendingReplace ?: return
        _uiState.update {
            it.copy(
                sheetDisplay = SheetDisplayState.NONE,
                pendingReplace = null,
                partitionOp = PartitionOpState(
                    isRunning = true,
                    statusText = "Preparing $finalPartName…",
                    progress = 0F,
                ),
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val pollJob = launch {
                while (isActive) {
                    delay(250)
                    val status = runCatching {
                        PrivilegedProvider.getService().partitionOpStatus
                    }.getOrNull().orEmpty()
                    val parts = status.split('|', limit = 3)
                    if (parts.size == 3) {
                        val done = parts[0].toLongOrNull() ?: 0L
                        val total = parts[1].toLongOrNull() ?: 0L
                        val prog = if (total > 0L) (done.toFloat() / total.toFloat()) else 0F
                        _uiState.update { st ->
                            st.copy(
                                partitionOp = st.partitionOp.copy(
                                    progress = prog.coerceIn(0F, 1F),
                                    statusText = parts[2].ifEmpty { "Working…" },
                                ),
                            )
                        }
                    }
                }
            }
            val result = try {
                val pfd = application.contentResolver.openFileDescriptor(pending.uri, "r")
                    ?: return@launch Unit.also {
                        _uiState.update { st ->
                            st.copy(
                                partitionOp = PartitionOpState(
                                    isError = true,
                                    lastMessage = "Unable to open selected file",
                                ),
                            )
                        }
                    }
                pfd.use {
                    PrivilegedProvider.getService().replaceDsuPartition(
                        pending.slot,
                        finalPartName,
                        it,
                        pending.newRawSizeBytes,
                        pending.isSparse,
                    )
                }
            } catch (e: Exception) {
                "Error: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                pollJob.cancel()
            }

            refreshDsuStatus()
            val ok = result == "OK"
            _uiState.update { st ->
                st.copy(
                    partitionOp = PartitionOpState(
                        isRunning = false,
                        isError = !ok,
                        lastMessage = if (ok) {
                            "Replaced $finalPartName (${DsuSafetyHelper.formatBytes(pending.newRawSizeBytes)}); userdata_gsi preserved."
                        } else {
                            result
                        },
                    ),
                )
            }
        }
    }

    fun onClickOpenRebuildUserdata() {
        if (!session.isRoot() || uiState.value.partitionOp.isRunning) return
        val insp = uiState.value.dsuInspection
        val slot = insp.activeSlot.ifEmpty { "dsu" }
        val udSize = insp.managedPartitions
            .firstOrNull { it.isUserdata }
            ?.sizeBytes ?: 0L
        val others = insp.managedPartitions
            .filter { !it.isUserdata }
            .joinToString(", ") { it.name }
        val availBytes = StatFs("/data").availableBytes
        _uiState.update {
            it.copy(
                pendingRebuild = PendingRebuildUserdata(
                    slot = slot,
                    currentSizeBytes = udSize,
                    availDataBytes = availBytes,
                    otherPartitionsText = others,
                ),
                sheetDisplay = SheetDisplayState.REBUILD_USERDATA,
            )
        }
    }

    fun onConfirmRebuildUserdata(sizeBytes: Long) {
        val pending = uiState.value.pendingRebuild ?: return
        _uiState.update {
            it.copy(
                sheetDisplay = SheetDisplayState.NONE,
                pendingRebuild = null,
                partitionOp = PartitionOpState(
                    isRunning = true,
                    statusText = "Rebuilding userdata_gsi…",
                    progress = 0F,
                ),
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val pollJob = launch {
                while (isActive) {
                    delay(250)
                    val status = runCatching {
                        PrivilegedProvider.getService().partitionOpStatus
                    }.getOrNull().orEmpty()
                    val parts = status.split('|', limit = 3)
                    if (parts.size == 3) {
                        val done = parts[0].toLongOrNull() ?: 0L
                        val total = parts[1].toLongOrNull() ?: 0L
                        val prog = if (total > 0L) (done.toFloat() / total.toFloat()) else 0F
                        _uiState.update { st ->
                            st.copy(
                                partitionOp = st.partitionOp.copy(
                                    progress = prog.coerceIn(0F, 1F),
                                    statusText = parts[2].ifEmpty { "Zero-filling userdata_gsi…" },
                                ),
                            )
                        }
                    }
                }
            }
            val result = try {
                PrivilegedProvider.getService().rebuildDsuUserdata(pending.slot, sizeBytes)
            } catch (e: Exception) {
                "Error: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                pollJob.cancel()
            }

            refreshDsuStatus()
            val ok = result == "OK"
            _uiState.update { st ->
                st.copy(
                    partitionOp = PartitionOpState(
                        isRunning = false,
                        isError = !ok,
                        lastMessage = if (ok) {
                            "Rebuilt userdata_gsi (${DsuSafetyHelper.formatBytes(sizeBytes)}); OS partitions preserved."
                        } else {
                            result
                        },
                    ),
                )
            }
        }
    }

    fun onClickRetryInstallation() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        startInstallation()
    }

    fun onClickUnmountSdCardAndRetry() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        session.preferences.isUnmountSdCard = true
        startInstallation()
    }

    fun onClickSetSeLinuxPermissive() {
        updateInstallationCard { it.copy(installationStep = InstallationStep.PROCESSING) }
        viewModelScope.launch {
            Shell.cmd("setenforce 0").exec()
            delay(5000)
            startInstallation()
        }
    }

    fun showDiscardSheet() = updateSheetState(SheetDisplayState.DISCARD_DSU)

    //
    // Userdata card
    //

    fun onCheckUserdataCard() =
        updateUserdataCard { it.copy(isSelected = !it.isSelected, text = "") }

    fun updateUserdataSize(input: String) {
        val selectedSize = FilenameUtils.getDigits(input)
        val sizeWithSuffix = FilenameUtils.appendToDigitsToString(input, "GB")
        Log.d(
            tag,
            "disabledStorageCheck: $disabledStorageCheck, selectedSize: $selectedSize, maximumAllowedForAllocation: $maximumAllowedForAllocation",
        )

        if (!disabledStorageCheck && selectedSize.isNotEmpty() && selectedSize.toInt() > maximumAllowedForAllocation) {
            val fixedSize =
                FilenameUtils.appendToDigitsToString("$maximumAllowedForAllocation", "GB")
            updateUserdataCard {
                it.copy(
                    text = fixedSize,
                    isError = true,
                    maximumAllowed = maximumAllowedForAllocation,
                )
            }
            viewModelScope.launch {
                delay(5000)
                updateUserdataCard { it.copy(isError = false) }
            }
            return
        }

        updateUserdataCard { it.copy(text = sizeWithSuffix) }
    }

    //
    // Image size card
    //

    fun onCheckImageSizeCard() {
        if (!uiState.value.imageSizeCard.isSelected) {
            updateSheetState(SheetDisplayState.IMAGESIZE_WARNING)
        } else {
            dismissSheet()
        }
        updateImageSizeCard { it.copy(isSelected = !it.isSelected, text = "") }
    }

    fun updateImageSize(input: String) {
        val inputWithSuffix = FilenameUtils.appendToDigitsToString(input, "b")
        updateImageSizeCard { it.copy(text = inputWithSuffix) }
    }

    //
    // File selection
    //

    fun takeUriPermission(uri: Uri) {
        application.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        viewModelScope.launch {
            if (storageManager.arePermissionsGrantedToFolder(uri.toString())) {
                updateStringPref(AppPrefs.SAF_PATH, uri.toString()) { initialChecks() }
            }
        }
    }

    fun getConfiguredUserdataBytes(): Long {
        val text = uiState.value.userDataCard.text
        val digits = FilenameUtils.getDigits(text)
        return if (digits.isNotEmpty()) {
            digits.toLong() * 1024L * 1024L * 1024L
        } else {
            DSUConstants.DEFAULT_USERDATA
        }
    }

    fun onFilesSelectionResult(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size == 1) {
            onFileSelectionResult(uris.first())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val items = mutableListOf<PendingMultiImageItem>()
            for (uri in uris) {
                val parsed = parseImageHeader(uri).getOrNull()
                if (parsed == null) {
                    updateInstallationCard { it.copy(isError = true, isTextFieldEnabled = false) }
                    delay(2000)
                    updateInstallationCard { it.copy(isError = false, isTextFieldEnabled = true) }
                    return@launch
                }
                val base = inferPartitionBaseName(parsed.fileName)
                items.add(
                    PendingMultiImageItem(
                        uri = uri,
                        fileName = parsed.fileName,
                        partName = base,
                        rawSizeBytes = parsed.rawSizeBytes,
                        isSparse = parsed.isSparse,
                        imageType = parsed.imageType,
                    ),
                )
            }
            val availBytes = StatFs("/data").availableBytes
            _uiState.update {
                it.copy(
                    pendingMultiInstall = PendingMultiInstall(
                        items = items.sortedBy { item -> prioritySortKey(item.partName) },
                        availDataBytes = availBytes,
                    ),
                    sheetDisplay = SheetDisplayState.MULTI_INSTALL_QUEUE,
                )
            }
        }
    }

    fun onConfirmMultiInstallQueue(items: List<PendingMultiImageItem>) {
        val sorted = items.sortedBy { prioritySortKey(it.partName) }
        val partitions = sorted.map { item ->
            ImagePartition(
                partitionName = item.partName,
                uri = item.uri,
                fileSize = item.rawSizeBytes,
            )
        }
        val display = "${partitions.size} images: ${partitions.joinToString(", ") { it.partitionName }}"
        session.userSelection.selectedFolderImages = partitions
        session.userSelection.selectedFileName = display
        session.userSelection.selectedFileUri = sorted.firstOrNull()?.uri ?: Uri.EMPTY
        _uiState.update {
            it.copy(
                sheetDisplay = SheetDisplayState.NONE,
                pendingMultiInstall = null,
                installationCard = it.installationCard.copy(
                    text = display,
                    isTextFieldEnabled = false,
                    isInstallable = true,
                ),
            )
        }
    }

    fun onFileSelectionResult(uri: Uri) {
        val filename = FilenameUtils.queryName(application.contentResolver, uri)
        val extension = filename.substringAfterLast(".", "")
        val supportedFiles = arrayListOf("gz", "xz", "img", "gzip")

        // DSU packages (zip files), are only supported in R+
        if (Build.VERSION.SDK_INT > 29) {
            supportedFiles.add("zip")
        }
        val isFileSupported = supportedFiles.contains(extension)
        Log.d(tag, "isFileSupported: $isFileSupported, extension: $extension, filename: $filename")

        if (!isFileSupported) {
            viewModelScope.launch {
                updateInstallationCard { it.copy(isError = true, isTextFieldEnabled = false) }
                delay(2000)
                updateInstallationCard { it.copy(isError = false, isTextFieldEnabled = true) }
            }
            return
        }

        session.userSelection.selectedFolderImages = emptyList()
        session.userSelection.selectedFileName = filename
        session.userSelection.selectedFileUri = uri
        updateInstallationCard {
            it.copy(
                text = filename,
                isTextFieldEnabled = false,
                isInstallable = true,
            )
        }
    }

    fun onFolderSelectionResult(treeUri: Uri) {
        val dir = DocumentFile.fromTreeUri(application, treeUri)
        val unsupported = setOf(
            "vbmeta",
            "boot",
            "userdata",
            "dtbo",
            "super_empty",
            "system_other",
            "scratch",
        )
        val priorityOrder = listOf("system", "system_ext", "product", "vendor", "odm")
        val found = (dir?.listFiles()?.toList() ?: emptyList())
            .filter { it.isFile && (it.name?.endsWith(".img") == true) }
            .mapNotNull { file ->
                val name = file.name ?: return@mapNotNull null
                val part = name.substringBeforeLast(".")
                if (unsupported.contains(part)) return@mapNotNull null
                ImagePartition(
                    partitionName = part,
                    uri = file.uri,
                    fileSize = file.length(),
                )
            }
            .sortedBy { img ->
                val idx = priorityOrder.indexOf(img.partitionName)
                if (idx >= 0) idx else priorityOrder.size
            }

        if (found.isEmpty()) {
            viewModelScope.launch {
                updateInstallationCard { it.copy(isError = true, isTextFieldEnabled = false) }
                delay(2000)
                updateInstallationCard { it.copy(isError = false, isTextFieldEnabled = true) }
            }
            return
        }

        val folderName = dir?.name ?: "Folder"
        val display = "$folderName (${found.joinToString(", ") { it.partitionName }})"
        session.userSelection.selectedFolderImages = found
        session.userSelection.selectedFileName = display
        session.userSelection.selectedFileUri = treeUri
        updateInstallationCard {
            it.copy(
                text = display,
                isTextFieldEnabled = false,
                isInstallable = true,
            )
        }
    }

    //
    // Read logs permission warning
    //

    fun grantReadLogs() {
        updateAdditionalCardState(AdditionalCardState.GRANTING_READ_LOGS_PERMISSION)
        val intent = Intent()
        intent.setClassName(
            BuildConfig.APPLICATION_ID,
            "${BuildConfig.APPLICATION_ID}.MainActivity",
        )
        intent.flags += Intent.FLAG_ACTIVITY_NEW_TASK
        PrivilegedProvider.run {
            grantPermission("android.permission.READ_LOGS")
            if (Build.VERSION.SDK_INT <= 30) {
                forceStopPackage(BuildConfig.APPLICATION_ID)
            }
            startActivity(intent)
        }
    }

    fun refuseReadLogs() {
        checkReadLogsPermission = false
        Log.d(tag, "checkReadLogsPermission: $checkReadLogsPermission")
        initialChecks()
    }

    fun showLogsWarning() {
        updateSheetState(SheetDisplayState.VIEW_LOGS)
    }

    //
    // Progress tracking
    //

    private fun onRootInstallationSuccess() {
        refreshDsuStatus()
        if (uiState.value.installationCard.installationStep != InstallationStep.ERROR_UNSAFE_USERDATA) {
            updateInstallationCard { it.copy(installationStep = InstallationStep.INSTALL_SUCCESS_REBOOT_DYN_OS) }
        }
    }

    private fun onInstallationSuccess() {
        refreshDsuStatus()
        if (uiState.value.installationCard.installationStep != InstallationStep.ERROR_UNSAFE_USERDATA) {
            updateInstallationCard { it.copy(installationStep = InstallationStep.INSTALL_SUCCESS) }
        }
    }

    private fun onLogLineReceived() {
        _uiState.update { it.copy(installationLogs = logger!!.logs) }
    }

    private fun onStepUpdate(step: InstallationStep) =
        updateInstallationCard { it.copy(installationStep = step) }

    private fun onPreparationProgressUpdate(progress: Float) =
        updateInstallationCard { it.copy(installationProgress = progress) }

    private fun onInstallationError(error: InstallationStep, errorContent: String) =
        updateInstallationCard {
            if (error == InstallationStep.ERROR_SELINUX && !session.isRoot()) {
                it.copy(
                    installationStep = InstallationStep.ERROR_SELINUX_ROOTLESS,
                    errorText = errorContent,
                )
            } else {
                it.copy(installationStep = error, errorText = errorContent)
            }
        }

    private fun onInstallationProgressUpdate(progress: Float, partition: String) =
        updateInstallationCard {
            it.copy(currentPartitionText = partition, installationProgress = progress)
        }

    private fun onCreatePartition(partition: String) =
        updateInstallationCard {
            it.copy(
                installationStep = InstallationStep.CREATING_PARTITION,
                currentPartitionText = partition,
            )
        }
}
