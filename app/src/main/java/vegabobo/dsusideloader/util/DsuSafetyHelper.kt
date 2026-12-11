package vegabobo.dsusideloader.util

import com.topjohnwu.superuser.Shell

data class DsuPartitionFile(
    val name: String,
    val sizeBytes: Long,
)

data class DsuManagedPartition(
    val name: String,
    val sizeBytes: Long,
    val isReadOnly: Boolean,
) {
    val displayName: String
        get() = name.removeSuffix("_gsi")

    val isUserdata: Boolean
        get() = name == "userdata_gsi"
}

data class DsuInspectionResult(
    val isRootAvailable: Boolean = false,
    val isInstalled: Boolean = false,
    val isInUse: Boolean = false,
    val isEnabled: Boolean = false,
    val activeSlot: String = "",
    val installStatus: String = "",
    val oneShotBoot: Boolean = false,
    val isBootedMarkerPresent: Boolean = false,
    val lpNames: List<String> = emptyList(),
    val partitionFiles: List<DsuPartitionFile> = emptyList(),
    val managedPartitions: List<DsuManagedPartition> = emptyList(),
    val dataBlockDev: String = "",
    val hostGsiFilesVisibleOnData: Boolean = false,
) {
    val hasUserdataGsiInLpNames: Boolean
        get() = if (lpNames.isNotEmpty()) {
            lpNames.any { it == "userdata_gsi" }
        } else {
            managedPartitions.any { it.name == "userdata_gsi" && it.sizeBytes > 0L } || hasUserdataImageFile
        }

    val hasUserdataImageFile: Boolean
        get() = partitionFiles.any {
            it.name.startsWith("userdata_gsi.img") && it.sizeBytes > 0L
        }

    val isSafeToBoot: Boolean
        get() = isInstalled &&
            (activeSlot.isNotEmpty() || !isEnabled) &&
            hasUserdataGsiInLpNames &&
            hasUserdataImageFile

    val isRunningDataIsolated: Boolean
        get() = !isInUse || !hostGsiFilesVisibleOnData

    fun safetyFailureReason(): String {
        val reasons = mutableListOf<String>()
        if (isEnabled && activeSlot.isEmpty()) {
            reasons.add("Missing /metadata/gsi/dsu/active")
        }
        if (!hasUserdataGsiInLpNames) {
            reasons.add("userdata_gsi is MISSING from /metadata/gsi/dsu/lp_names (lp_names=${lpNames.joinToString(",")})")
        }
        if (!hasUserdataImageFile) {
            reasons.add("userdata_gsi.img.* is missing or empty in /data/gsi/dsu/$activeSlot/")
        }
        if (installStatus.isNotEmpty() &&
            installStatus != "0" &&
            installStatus != "ok" &&
            (isEnabled || installStatus != "disabled")
        ) {
            reasons.add("install_status=$installStatus")
        }
        return reasons.joinToString("; ")
    }
}

object DsuSafetyHelper {

    private const val METADATA_DSU_DIR = "/metadata/gsi/dsu"
    private const val DATA_DSU_DIR = "/data/gsi/dsu"

    fun inspect(
        isInstalled: Boolean,
        isInUse: Boolean,
        isEnabled: Boolean,
        rawBackingPartitions: List<String> = emptyList(),
    ): DsuInspectionResult {
        if (!Shell.getShell().isRoot) {
            return DsuInspectionResult(
                isRootAvailable = false,
                isInstalled = isInstalled,
                isInUse = isInUse,
                isEnabled = isEnabled,
            )
        }

        val cmd = """
            SLOT=""
            if [ -f $METADATA_DSU_DIR/active ]; then
                SLOT=$(tr -d '\r\n' < $METADATA_DSU_DIR/active 2>/dev/null)
            fi
            STATUS=""
            if [ -f $METADATA_DSU_DIR/install_status ]; then
                STATUS=$(tr -d '\r\n' < $METADATA_DSU_DIR/install_status 2>/dev/null)
            fi
            ONESHOT=0
            [ -f $METADATA_DSU_DIR/one_shot_boot ] && ONESHOT=1
            BOOTED=0
            [ -f $METADATA_DSU_DIR/booted ] && BOOTED=1
            DATADEV=$(getprop dev.mnt.dev.data 2>/dev/null)
            echo "SLOT=${'$'}SLOT"
            echo "STATUS=${'$'}STATUS"
            echo "ONESHOT=${'$'}ONESHOT"
            echo "BOOTED=${'$'}BOOTED"
            echo "DATADEV=${'$'}DATADEV"
            if [ -f $METADATA_DSU_DIR/lp_names ]; then
                while IFS= read -r line || [ -n "${'$'}line" ]; do
                    line=$(echo "${'$'}line" | tr -d '\r\n ')
                    [ -n "${'$'}line" ] && echo "LP=${'$'}line"
                done < $METADATA_DSU_DIR/lp_names
            fi
            CHECK_SLOT="${'$'}SLOT"
            [ -z "${'$'}CHECK_SLOT" ] && CHECK_SLOT="dsu"
            if [ -d "$DATA_DSU_DIR/${'$'}CHECK_SLOT" ]; then
                for f in "$DATA_DSU_DIR/${'$'}CHECK_SLOT"/*; do
                    [ -e "${'$'}f" ] || continue
                    SZ=$(stat -c %s "${'$'}f" 2>/dev/null || wc -c < "${'$'}f" 2>/dev/null || echo 0)
                    echo "FILE=${'$'}{f##*/}:${'$'}SZ"
                done
            fi
            HOST_VISIBLE=0
            if [ -f "$DATA_DSU_DIR/${'$'}CHECK_SLOT/system_gsi.img.0000" ] || [ -f "$DATA_DSU_DIR/${'$'}CHECK_SLOT/userdata_gsi.img.0000" ]; then
                HOST_VISIBLE=1
            fi
            echo "HOST_VISIBLE=${'$'}HOST_VISIBLE"
        """.trimIndent()

        val lines = Shell.cmd(cmd).exec().out
        var activeSlot = ""
        var installStatus = ""
        var oneShotBoot = false
        var booted = false
        var dataDev = ""
        var hostVisible = false
        val lpNames = mutableListOf<String>()
        val files = mutableListOf<DsuPartitionFile>()

        for (raw in lines) {
            val line = raw.trim()
            when {
                line.startsWith("SLOT=") -> activeSlot = line.removePrefix("SLOT=").trim()
                line.startsWith("STATUS=") -> installStatus = line.removePrefix("STATUS=").trim()
                line.startsWith("ONESHOT=") -> oneShotBoot = line.removePrefix("ONESHOT=") == "1"
                line.startsWith("BOOTED=") -> booted = line.removePrefix("BOOTED=") == "1"
                line.startsWith("DATADEV=") -> dataDev = line.removePrefix("DATADEV=").trim()
                line.startsWith("HOST_VISIBLE=") -> hostVisible = line.removePrefix("HOST_VISIBLE=") == "1"
                line.startsWith("LP=") -> {
                    line.removePrefix("LP=")
                        .split(',', ' ', '\t')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { token ->
                            if (!lpNames.contains(token)) lpNames.add(token)
                        }
                }
                line.startsWith("FILE=") -> {
                    val payload = line.removePrefix("FILE=")
                    val idx = payload.lastIndexOf(':')
                    if (idx > 0) {
                        val fname = payload.substring(0, idx)
                        val fsize = payload.substring(idx + 1).toLongOrNull() ?: 0L
                        files.add(DsuPartitionFile(fname, fsize))
                    }
                }
            }
        }

        val parsedManaged = rawBackingPartitions.mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size >= 3) {
                DsuManagedPartition(
                    name = parts[0],
                    sizeBytes = parts[1].toLongOrNull() ?: 0L,
                    isReadOnly = parts[2].toBooleanStrictOrNull() ?: true,
                )
            } else {
                null
            }
        }

        return DsuInspectionResult(
            isRootAvailable = true,
            isInstalled = isInstalled,
            isInUse = isInUse,
            isEnabled = isEnabled,
            activeSlot = activeSlot,
            installStatus = installStatus,
            oneShotBoot = oneShotBoot,
            isBootedMarkerPresent = booted,
            lpNames = lpNames,
            partitionFiles = files,
            managedPartitions = parsedManaged,
            dataBlockDev = dataDev,
            hostGsiFilesVisibleOnData = hostVisible,
        )
    }

    fun forceCleanupResidualDsu() {
        if (!Shell.getShell().isRoot) return
        Shell.cmd(
            "gsi_tool wipe 2>/dev/null || true",
            "rm -rf /data/gsi/dsu/* /metadata/gsi/dsu/* 2>/dev/null || true",
        ).exec()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return String.format("%.2f GB", gb)
        val mb = bytes / (1024.0 * 1024.0)
        if (mb >= 1.0) return String.format("%.1f MB", mb)
        val kb = bytes / 1024.0
        return String.format("%.0f KB", kb)
    }
}
