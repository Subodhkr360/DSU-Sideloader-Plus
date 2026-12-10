package vegabobo.dsusideloader.service

import android.app.IActivityManager
import android.content.Intent
import android.content.pm.IPackageManager
import android.gsi.GsiProgress
import android.gsi.IGsiService
import android.gsi.IImageService
import android.gsi.IProgressCallback
import android.gsi.MappedImage
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.StatFs
import android.os.SystemProperties
import android.os.image.IDynamicSystemService
import android.os.storage.IStorageManager
import android.os.storage.VolumeInfo
import android.util.Log
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess
import org.lsposed.hiddenapibypass.HiddenApiBypass
import vegabobo.dsusideloader.BuildConfig
import vegabobo.dsusideloader.IPrivilegedService

class PrivilegedService : IPrivilegedService.Stub() {

    override fun exit() {
        destroy()
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun getBinder(service: String): IBinder {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = HiddenApiBypass.invoke(serviceManager, null, "getService", service)
        return binder as IBinder
    }

    fun setProp(key: String, value: String) {
        try {
            SystemProperties.set(key, value)
        } catch (e: Exception) {
            Log.w(BuildConfig.APPLICATION_ID, e.stackTraceToString())
        }
    }

    override fun setDynProp() {
        setProp("persist.sys.fflag.override.settings_dynamic_system", "true")
    }

    override fun getUid(): Int {
        return Process.myUid()
    }

    //
    // Activity Manager
    //

    private var ACTIVITY_MANAGER: IActivityManager? = null

    private fun requiresActivityManager() {
        if (ACTIVITY_MANAGER == null) {
            ACTIVITY_MANAGER = IActivityManager.Stub.asInterface(getBinder("activity"))
        }
    }

    override fun startActivity(intent: Intent?) {
        requiresActivityManager()
        val callerPackage =
            if (uid == 2000 || uid == 0) "com.android.shell" else BuildConfig.APPLICATION_ID

        if (Build.VERSION.SDK_INT > 29) {
            ACTIVITY_MANAGER!!.startActivityAsUserWithFeature(
                null,
                callerPackage,
                null,
                intent,
                null,
                null,
                null,
                0,
                0,
                null,
                null,
                0,
            )
        } else {
            ACTIVITY_MANAGER!!.startActivityAsUser(
                null,
                callerPackage,
                intent,
                null,
                null,
                null,
                0,
                0,
                null,
                null,
                0,
            )
        }
    }

    override fun forceStopPackage(packageName: String?) {
        requiresActivityManager()
        ACTIVITY_MANAGER!!.forceStopPackage(packageName, 0)
    }

    //
    // Package Manager
    //

    private var PACKAGE_MANAGER: IPackageManager? = null

    private fun requiresPackageManager() {
        if (PACKAGE_MANAGER == null) {
            PACKAGE_MANAGER = IPackageManager.Stub.asInterface(getBinder("package"))
        }
    }

    override fun grantPermission(permissionName: String?) {
        requiresPackageManager()
        PACKAGE_MANAGER!!.grantRuntimePermission(BuildConfig.APPLICATION_ID, permissionName, 0)
    }

    //
    // Storage Manager
    //

    private var STORAGE_MANAGER: IStorageManager? = null

    private fun requiresStorageManager() {
        if (STORAGE_MANAGER == null) {
            STORAGE_MANAGER = IStorageManager.Stub.asInterface(getBinder("mount"))
        }
    }

    override fun getVolumes(): List<VolumeInfo> {
        requiresStorageManager()
        val vols = ArrayList<VolumeInfo>()
        vols.addAll(STORAGE_MANAGER!!.getVolumes(0))
        return vols
    }

    override fun unmount(volId: String?) {
        requiresStorageManager()
        STORAGE_MANAGER!!.unmount(volId)
    }

    override fun mount(volId: String?) {
        requiresStorageManager()
        STORAGE_MANAGER!!.mount(volId)
    }

    /**
     * Dynamic System Service
     *
     * Most methods are using @EnforcePermission("MANAGE_DYNAMIC_SYSTEM")
     * they are only accessible via root or as system app (proper installed)
     * Shizuku is able to call those methods, but they won't work as shell (2000)
     * since MANAGE_DYNAMIC_SYSTEM is required, and shell does not have it
     *
     * On stock Android, shell is able to install GSIs via DSU over Dynamic System Updates app
     * that has MANAGE_DYNAMIC_SYSTEM permission, shell has only INSTALL_DYNAMIC_SYSTEM
     */

    private var DYNAMIC_SYSTEM: IDynamicSystemService? = null

    private fun requiresDynamicSystem() {
        if (DYNAMIC_SYSTEM == null) {
            DYNAMIC_SYSTEM = IDynamicSystemService.Stub.asInterface(getBinder("dynamic_system"))
        }
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun closePartition(): Boolean {
        if (Build.VERSION.SDK_INT <= 30) {
            // Android R does not seem to close partition?
            // closePartition() was implemented on S
            return true
        }
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.closePartition()
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun finishInstallation(): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.finishInstallation()
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun getInstallationProgress(): GsiProgress? {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.installationProgress
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun abort(): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.abort()
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun isEnabled(): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.isEnabled
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun remove(): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.remove()
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM — Hard-enforces oneShot = true (Sticky DSU completely disabled)
    override fun setEnable(enable: Boolean): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.setEnable(enable, true)
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun startInstallation(dsuSlot: String?): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.startInstallation(dsuSlot)
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun createPartition(name: String?, size: Long, readOnly: Boolean): Int {
        requiresDynamicSystem()
        // Below T, createPartition returns boolean
        if (Build.VERSION.SDK_INT < 33) {
            val result = HiddenApiBypass.invoke(
                DYNAMIC_SYSTEM!!.javaClass,
                DYNAMIC_SYSTEM!!,
                "createPartition",
                name,
                size,
                readOnly,
            )
            return if (result as Boolean) IGsiService.INSTALL_OK else IGsiService.INSTALL_ERROR_GENERIC
        }
        return DYNAMIC_SYSTEM!!.createPartition(name, size, readOnly)
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun setAshmem(fd: ParcelFileDescriptor?, size: Long): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.setAshmem(fd, size)
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun submitFromAshmem(bytes: Long): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.submitFromAshmem(bytes)
    }

    // REQUIRES MANAGE_DYNAMIC_SYSTEM
    override fun suggestScratchSize(): Long {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.suggestScratchSize()
    }

    override fun isInUse(): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.isInUse
    }

    override fun isInstalled(): Boolean {
        requiresDynamicSystem()
        return DYNAMIC_SYSTEM!!.isInstalled
    }

    //
    // Live DSU Partition Manager (IGsiService + IImageService)
    //

    private val opBytesDone = AtomicLong(0L)
    private val opBytesTotal = AtomicLong(0L)
    private val opLabel = AtomicReference("")
    private val opLock = Any()

    private fun requireGsiService(): IGsiService {
        val serviceManager = Class.forName("android.os.ServiceManager")
        var binder = HiddenApiBypass.invoke(serviceManager, null, "getService", "gsiservice") as IBinder?
        if (binder == null) {
            binder = HiddenApiBypass.invoke(serviceManager, null, "waitForService", "gsiservice") as IBinder?
        }
        return IGsiService.Stub.asInterface(
            binder ?: throw IllegalStateException("Unable to bind gsiservice"),
        )
    }

    private fun resolveDsuSlot(gsi: IGsiService, requestedSlot: String): String {
        val clean = requestedSlot.trim()
        if (clean.isNotEmpty() && !clean.contains("/") && !clean.contains("..")) {
            return clean
        }
        val active = runCatching { gsi.activeDsuSlot }.getOrNull().orEmpty().trim()
        if (active.isNotEmpty()) return active
        val slots = runCatching { gsi.installedDsuSlots }.getOrNull().orEmpty()
        return slots.firstOrNull { it.isNotBlank() } ?: "dsu"
    }

    private fun computeBackingSizeBytes(slot: String, name: String): Long {
        val dir = File("/data/gsi/dsu/$slot")
        val files = dir.listFiles() ?: return 0L
        val prefix = "$name.img."
        var total = 0L
        for (f in files) {
            if (f.isFile && f.name.startsWith(prefix)) {
                total += f.length()
            }
        }
        return total
    }

    private fun normalizeGsiName(partName: String): String {
        val trimmed = partName.trim().lowercase()
        require(trimmed.isNotEmpty() && !trimmed.contains("/") && !trimmed.contains("..")) {
            "Invalid partition name: $partName"
        }
        return if (trimmed.endsWith("_gsi")) trimmed else "${trimmed}_gsi"
    }

    private fun readFully(input: InputStream, buf: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) throw EOFException("Unexpected EOF ($off/$len)")
            off += n
        }
    }

    private fun writeSparseStream(
        input: InputStream,
        fos: FileOutputStream,
        expectedRawSize: Long,
    ) {
        val bis = BufferedInputStream(input, 1024 * 1024)
        val fhdr = ByteArray(28)
        readFully(bis, fhdr, 28)
        val fbb = ByteBuffer.wrap(fhdr).order(ByteOrder.LITTLE_ENDIAN)
        if (fbb.getInt(0) != -305725638) { // 0xed26ff3a
            throw IllegalArgumentException("Invalid sparse magic")
        }
        val fileHdrSz = fbb.getShort(8).toInt() and 0xffff
        if (fileHdrSz > 28) {
            var skipRem = (fileHdrSz - 28).toLong()
            while (skipRem > 0) {
                val s = bis.skip(skipRem)
                if (s <= 0) throw EOFException("Failed skipping sparse file header")
                skipRem -= s
            }
        }
        val blkSz = fbb.getInt(12)
        val totalChunks = fbb.getInt(20)
        require(blkSz >= 4096 && blkSz % 4 == 0) { "Invalid sparse block size: $blkSz" }

        val chdr = ByteArray(12)
        val buf = ByteArray(4 * 1024 * 1024)
        val zeroPage = ByteArray(blkSz)
        var written = 0L

        for (c in 0 until totalChunks) {
            readFully(bis, chdr, 12)
            val cbb = ByteBuffer.wrap(chdr).order(ByteOrder.LITTLE_ENDIAN)
            val ctype = cbb.getShort(0).toInt() and 0xffff
            val chdrSz = cbb.getShort(2).toInt() and 0xffff
            val chunkBlks = cbb.getInt(4).toLong() and 0xffffffffL
            val dataBytes = cbb.getInt(8).toLong() and 0xffffffffL
            val payloadBytes = dataBytes - chdrSz
            if (chdrSz > 12) {
                var skipRem = (chdrSz - 12).toLong()
                while (skipRem > 0) {
                    val s = bis.skip(skipRem)
                    if (s <= 0) throw EOFException("Failed skipping chunk header")
                    skipRem -= s
                }
            }
            val outBytes = chunkBlks * blkSz.toLong()
            when (ctype) {
                0xCAC1 -> {
                    var rem = outBytes
                    while (rem > 0) {
                        val n = bis.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (n <= 0) throw EOFException("Unexpected EOF in RAW chunk")
                        fos.write(buf, 0, n)
                        rem -= n
                        written += n
                        opBytesDone.set(written)
                    }
                }
                0xCAC2 -> {
                    val fillPat = ByteArray(4)
                    readFully(bis, fillPat, 4)
                    val fillBlk = ByteArray(blkSz)
                    var pos = 0
                    while (pos < blkSz) {
                        System.arraycopy(fillPat, 0, fillBlk, pos, 4)
                        pos += 4
                    }
                    for (b in 0L until chunkBlks) {
                        fos.write(fillBlk)
                    }
                    written += outBytes
                    opBytesDone.set(written)
                }
                0xCAC3 -> {
                    for (b in 0L until chunkBlks) {
                        fos.write(zeroPage)
                    }
                    written += outBytes
                    opBytesDone.set(written)
                }
                0xCAC4 -> {
                    var skipRem = payloadBytes
                    while (skipRem > 0) {
                        val s = bis.skip(skipRem)
                        if (s <= 0) throw EOFException("Failed skipping CRC32 chunk")
                        skipRem -= s
                    }
                }
                else -> throw IllegalArgumentException("Unsupported sparse chunk type 0x${ctype.toString(16)}")
            }
        }
        if (written != expectedRawSize) {
            throw IllegalStateException("Unsparsed size mismatch: wrote $written vs expected $expectedRawSize")
        }
    }

    override fun getDsuPartitions(slot: String?): List<String> {
        return try {
            val gsi = requireGsiService()
            if (!gsi.isGsiInstalled) return emptyList()
            val resolvedSlot = resolveDsuSlot(gsi, slot.orEmpty())
            val ims = gsi.openImageService("dsu/$resolvedSlot") ?: return emptyList()
            val images = ims.allBackingImages.orEmpty()
            images.map { name ->
                val size = computeBackingSizeBytes(resolvedSlot, name)
                val ro = name != "userdata_gsi"
                "$name|$size|$ro"
            }.sortedWith(
                compareBy<String>(
                    { it.startsWith("userdata_gsi|") },
                    { it.substringBefore("|") },
                ),
            )
        } catch (e: Exception) {
            Log.e(BuildConfig.APPLICATION_ID, "getDsuPartitions failed", e)
            emptyList()
        }
    }

    override fun getPartitionOpStatus(): String {
        return "${opBytesDone.get()}|${opBytesTotal.get()}|${opLabel.get()}"
    }

    private fun ensureLpNameIfPresent(partGsi: String) {
        val lpNamesFile = File("/metadata/gsi/dsu/lp_names")
        if (!lpNamesFile.exists() || !lpNamesFile.isFile) return
        val existing = lpNamesFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        if (!existing.contains(partGsi)) {
            lpNamesFile.appendText(
                if (lpNamesFile.readText().let { it.isEmpty() || it.endsWith("\n") }) {
                    "$partGsi\n"
                } else {
                    "\n$partGsi\n"
                },
            )
        }
    }

    private fun streamAndReplaceSingleImage(
        ims: IImageService,
        partGsi: String,
        inputPfd: ParcelFileDescriptor,
        rawSize: Long,
        isSparse: Boolean,
        prefixLabel: String,
    ) {
        opBytesDone.set(0L)
        opBytesTotal.set(rawSize)
        opLabel.set("${prefixLabel}Allocating $partGsi…")

        if (ims.backingImageExists(partGsi)) {
            if (ims.isImageMapped(partGsi)) {
                ims.unmapImageDevice(partGsi)
            }
            ims.deleteBackingImage(partGsi)
        }

        val cb = object : IProgressCallback.Stub() {
            override fun onProgress(current: Long, total: Long) {}
        }
        ims.createBackingImage(partGsi, rawSize, IImageService.CREATE_IMAGE_READONLY, cb)

        val mapped = MappedImage()
        ims.mapImageDevice(partGsi, 10000, mapped)
        val devPath = mapped.path
            ?: throw IllegalStateException("mapImageDevice returned null path for $partGsi")
        require(devPath.startsWith("/dev/block/")) {
            "Unsafe mapped device path: $devPath"
        }

        opLabel.set("${prefixLabel}Writing $partGsi…")
        try {
            FileInputStream(inputPfd.fileDescriptor).use { fis ->
                FileOutputStream(devPath).use { fos ->
                    if (isSparse) {
                        writeSparseStream(fis, fos, rawSize)
                    } else {
                        val buf = ByteArray(4 * 1024 * 1024)
                        var total = 0L
                        while (total < rawSize) {
                            val want = minOf(buf.size.toLong(), rawSize - total).toInt()
                            val n = fis.read(buf, 0, want)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            total += n
                            opBytesDone.set(total)
                        }
                        if (total != rawSize) {
                            throw EOFException("Short image write: $total/$rawSize bytes")
                        }
                    }
                    fos.flush()
                    fos.fd.sync()
                }
            }
        } finally {
            runCatching { ims.unmapImageDevice(partGsi) }
        }

        ensureLpNameIfPresent(partGsi)
        opBytesDone.set(rawSize)
    }

    override fun replaceDsuPartition(
        slot: String?,
        partName: String?,
        fd: ParcelFileDescriptor?,
        rawSize: Long,
        isSparse: Boolean,
    ): String {
        if (fd == null) return "Error: null file descriptor"
        return fd.use { inputPfd ->
            replaceDsuPartitionsBatch(
                slot,
                arrayOf(partName.orEmpty()),
                arrayOf(inputPfd),
                longArrayOf(rawSize),
                booleanArrayOf(isSparse),
            )
        }
    }

    override fun replaceDsuPartitionsBatch(
        slot: String?,
        partNames: Array<out String>?,
        fds: Array<out ParcelFileDescriptor>?,
        rawSizes: LongArray?,
        isSparses: BooleanArray?,
    ): String {
        synchronized(opLock) {
            var disabledForWrite = false
            val fdList = fds.orEmpty().toList()
            try {
                if (partNames == null || rawSizes == null || isSparses == null ||
                    partNames.isEmpty() ||
                    partNames.size != fdList.size ||
                    partNames.size != rawSizes.size ||
                    partNames.size != isSparses.size
                ) {
                    return "Error: mismatched batch partition arguments"
                }

                val gsi = requireGsiService()
                if (gsi.isGsiRunning) return "Error: cannot modify partitions while booted in DSU"
                if (gsi.isGsiInstallInProgress) return "Error: another DSU installation is in progress"
                if (!gsi.isGsiInstalled) return "Error: no DSU installation detected"

                val resolvedSlot = resolveDsuSlot(gsi, slot.orEmpty())
                val normalizedNames = partNames.map { normalizeGsiName(it) }
                if (normalizedNames.any { it == "userdata_gsi" }) {
                    return "Error: use Rebuild Userdata to modify userdata_gsi"
                }
                if (normalizedNames.toSet().size != normalizedNames.size) {
                    return "Error: duplicate target partition in batch"
                }
                for (i in rawSizes.indices) {
                    val sz = rawSizes[i]
                    if (sz <= 0L || sz % 4096L != 0L) {
                        return "Error: invalid image size $sz for ${normalizedNames[i]} (must be >0 and 4K-aligned)"
                    }
                }

                val ims = gsi.openImageService("dsu/$resolvedSlot")
                    ?: return "Error: openImageService(dsu/$resolvedSlot) returned null"

                val existingImages = ims.allBackingImages.orEmpty()
                if (!existingImages.contains("userdata_gsi") ||
                    computeBackingSizeBytes(resolvedSlot, "userdata_gsi") <= 0L
                ) {
                    return "Error: safety block — userdata_gsi missing in slot $resolvedSlot"
                }

                var runningDelta = 0L
                var peakExtra = 0L
                for (i in normalizedNames.indices) {
                    val pGsi = normalizedNames[i]
                    val currentPartSize = if (existingImages.contains(pGsi)) {
                        computeBackingSizeBytes(resolvedSlot, pGsi)
                    } else {
                        0L
                    }
                    runningDelta += (rawSizes[i] - currentPartSize)
                    if (runningDelta > peakExtra) peakExtra = runningDelta
                }
                val availBytes = StatFs("/data").availableBytes
                val neededExtra = maxOf(0L, peakExtra) + 1024L * 1024L * 1024L
                if (availBytes < neededExtra) {
                    return "Error: insufficient free space on /data (need=${neededExtra / (1024 * 1024)} MB incl. 1 GiB safety headroom, avail=${availBytes / (1024 * 1024)} MB)"
                }

                val wasEnabled = gsi.isGsiEnabled
                if (wasEnabled) {
                    opLabel.set("Disabling DSU slot safely…")
                    check(gsi.disableGsi()) { "Failed to disable DSU slot before write" }
                    disabledForWrite = true
                }

                val totalParts = normalizedNames.size
                for (i in normalizedNames.indices) {
                    val prefix = if (totalParts > 1) "(${i + 1}/$totalParts) " else ""
                    streamAndReplaceSingleImage(
                        ims = ims,
                        partGsi = normalizedNames[i],
                        inputPfd = fdList[i],
                        rawSize = rawSizes[i],
                        isSparse = isSparses[i],
                        prefixLabel = prefix,
                    )
                }

                opLabel.set("Syncing metadata…")
                val afterImages = ims.allBackingImages.orEmpty()
                if (!afterImages.contains("userdata_gsi") ||
                    !normalizedNames.all { afterImages.contains(it) }
                ) {
                    return "Error: post-write verification failed ($afterImages) — DSU left disabled for safety"
                }

                if (wasEnabled) {
                    val rc = gsi.enableGsi(true, resolvedSlot)
                    if (rc != IGsiService.INSTALL_OK) {
                        return "Error: enableGsi sync failed (rc=$rc) — DSU left disabled"
                    }
                }

                opLabel.set("Done")
                return "OK"
            } catch (e: Exception) {
                Log.e(BuildConfig.APPLICATION_ID, "replaceDsuPartitionsBatch failed", e)
                val suffix = if (disabledForWrite) " (DSU disabled for safety — retry or wipe before booting)" else ""
                return "Error: ${e.message ?: e.javaClass.simpleName}$suffix"
            } finally {
                fdList.forEach { pfd -> runCatching { pfd.close() } }
                if (opLabel.get() != "Done") {
                    opLabel.set("")
                }
            }
        }
    }

    override fun rebuildDsuUserdata(slot: String?, sizeBytes: Long): String {
        synchronized(opLock) {
            var disabledForWrite = false
            return try {
                val gsi = requireGsiService()
                if (gsi.isGsiRunning) return "Error: cannot rebuild userdata while booted in DSU"
                if (gsi.isGsiInstallInProgress) return "Error: another DSU installation is in progress"
                if (!gsi.isGsiInstalled) return "Error: no DSU installation detected"
                if (sizeBytes < 256L * 1024L * 1024L || sizeBytes % 4096L != 0L) {
                    return "Error: invalid userdata size ($sizeBytes bytes)"
                }

                val resolvedSlot = resolveDsuSlot(gsi, slot.orEmpty())
                val ims = gsi.openImageService("dsu/$resolvedSlot")
                    ?: return "Error: openImageService(dsu/$resolvedSlot) returned null"

                val existingSize = if (ims.backingImageExists("userdata_gsi")) {
                    computeBackingSizeBytes(resolvedSlot, "userdata_gsi")
                } else {
                    0L
                }
                val availBytes = StatFs("/data").availableBytes
                val neededExtra = maxOf(0L, sizeBytes - existingSize) + 1024L * 1024L * 1024L
                if (availBytes < neededExtra) {
                    return "Error: insufficient free space on /data (need=${neededExtra / (1024 * 1024)} MB incl. 1 GiB safety headroom, avail=${availBytes / (1024 * 1024)} MB)"
                }

                val wasEnabled = gsi.isGsiEnabled
                if (wasEnabled) {
                    opLabel.set("Disabling DSU slot safely…")
                    check(gsi.disableGsi()) { "Failed to disable DSU slot before userdata rebuild" }
                    disabledForWrite = true
                }

                opBytesDone.set(0L)
                opBytesTotal.set(sizeBytes)
                opLabel.set("Rebuilding userdata_gsi…")

                if (ims.backingImageExists("userdata_gsi")) {
                    if (ims.isImageMapped("userdata_gsi")) {
                        ims.unmapImageDevice("userdata_gsi")
                    }
                    ims.deleteBackingImage("userdata_gsi")
                }

                val cb = object : IProgressCallback.Stub() {
                    override fun onProgress(current: Long, total: Long) {
                        opBytesDone.set(current)
                        if (total > 0L) opBytesTotal.set(total)
                    }
                }
                ims.createBackingImage("userdata_gsi", sizeBytes, IImageService.CREATE_IMAGE_ZERO_FILL, cb)

                // Clean only DSU slot metadata encryption keys if present
                val keyDir = File("/metadata/vold/metadata_encryption/dsu/$resolvedSlot")
                if (keyDir.exists() && keyDir.isDirectory &&
                    keyDir.canonicalPath.startsWith("/metadata/vold/metadata_encryption/dsu/")
                ) {
                    keyDir.listFiles()?.forEach { child ->
                        runCatching { child.deleteRecursively() }
                    }
                }

                if (!ims.allBackingImages.orEmpty().contains("userdata_gsi")) {
                    return "Error: userdata_gsi missing after rebuild — DSU left disabled for safety"
                }

                if (wasEnabled) {
                    val rc = gsi.enableGsi(true, resolvedSlot)
                    if (rc != IGsiService.INSTALL_OK) {
                        return "Error: enableGsi sync failed (rc=$rc) — DSU left disabled"
                    }
                }
                opBytesDone.set(sizeBytes)
                opLabel.set("Done")
                "OK"
            } catch (e: Exception) {
                Log.e(BuildConfig.APPLICATION_ID, "rebuildDsuUserdata failed", e)
                val suffix = if (disabledForWrite) " (DSU disabled for safety — retry or wipe before booting)" else ""
                "Error: ${e.message ?: e.javaClass.simpleName}$suffix"
            } finally {
                if (opLabel.get() != "Done") {
                    opLabel.set("")
                }
            }
        }
    }
}
