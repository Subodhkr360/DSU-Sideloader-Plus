package vegabobo.dsusideloader.installer.root

import android.app.Application
import android.gsi.IGsiService
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.os.StatFs
import android.util.Log
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.URL
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.lsposed.hiddenapibypass.HiddenApiBypass
import vegabobo.dsusideloader.model.DSUInstallationSource
import vegabobo.dsusideloader.model.ImagePartition
import vegabobo.dsusideloader.model.Type
import vegabobo.dsusideloader.preparation.InstallationStep
import vegabobo.dsusideloader.service.PrivilegedProvider
import vegabobo.dsusideloader.util.DsuSafetyHelper

/**
 * DSU Installer implementation using Android APIs
 * Based on InstallationAsyncTask from DynamicSystemInstallationService
 * DynamicSystemInstallationService/src/com/android/dynsystem/InstallationAsyncTask.java
 *
 * Calling APIs directly to install images are fast, because we can apply images directly
 * instead of preparing a file exclusively to install via DSU system-app
 * also, having access to APIs make everything more flexible.
 *
 * Unfortunately, this implementation has a downside, it requires "MANAGE_DYNAMIC_SYSTEM"
 * and this permission has a protection level of "signature".
 *
 * That's why this installation way requires root.
 */
class DSUInstaller(
    private val application: Application,
    private val userdataSize: Long,
    private val dsuInstallation: DSUInstallationSource,
    private var installationJob: Job = Job(),
    private val onInstallationError: (error: InstallationStep, errorInfo: String) -> Unit,
    private val onInstallationProgressUpdate: (progress: Float, partition: String) -> Unit,
    private val onCreatePartition: (partition: String) -> Unit,
    private val onInstallationStepUpdate: (step: InstallationStep) -> Unit,
    private val onInstallationSuccess: () -> Unit,
) : () -> Unit, DynamicSystemImpl() {

    private val tag = this.javaClass.simpleName

    object Constants {
        const val DEFAULT_SLOT = "dsu"
        const val SHARED_MEM_SIZE: Int = 524288
        const val MIN_PROGRESS_TO_PUBLISH = (1 shl 27).toLong()
    }

    private class MappedMemoryBuffer(var mBuffer: ByteBuffer?) :
        AutoCloseable {
        override fun close() {
            if (mBuffer != null) {
                SharedMemory.unmap(mBuffer!!)
                mBuffer = null
            }
        }
    }

    private val UNSUPPORTED_PARTITIONS: List<String> = listOf(
        "vbmeta",
        "boot",
        "userdata",
        "dtbo",
        "super_empty",
        "system_other",
        "scratch",
    )

    private fun isPartitionSupported(partitionName: String): Boolean =
        !UNSUPPORTED_PARTITIONS.contains(partitionName)

    private fun getFdDup(sharedMemory: SharedMemory): ParcelFileDescriptor {
        return HiddenApiBypass.invoke(
            sharedMemory.javaClass,
            sharedMemory,
            "getFdDup",
        ) as ParcelFileDescriptor
    }

    private fun shouldInstallEntry(name: String): Boolean {
        val fileName = name.substringAfterLast("/")
        if (!fileName.endsWith(".img")) {
            return false
        }
        val partitionName = fileName.substringBeforeLast(".")
        return isPartitionSupported(partitionName)
    }

    private fun publishProgress(bytesRead: Long, totalBytes: Long, partition: String) {
        var progress = 0F
        if (totalBytes > 0L && bytesRead > 0L) {
            progress = (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0F, 1F)
        }
        val pct = (progress * 100).toInt()
        val label = if (partition.contains("/")) "$partition ($pct%)" else partition
        onInstallationProgressUpdate(progress, label)
    }

    private fun installWritablePartition(
        partition: String,
        partitionSize: Long,
        readOnly: Boolean = false,
    ) {
        val job = Job()
        CoroutineScope(Dispatchers.IO + job).launch {
            createNewPartition(partition, partitionSize, readOnly)
            job.complete()
        }
        publishProgress(0L, partitionSize, partition)
        var prevInstalledSize = 0L
        while (job.isActive) {
            val installedSize = installationProgress.bytes_processed
            if (installedSize > prevInstalledSize + Constants.MIN_PROGRESS_TO_PUBLISH) {
                prevInstalledSize = installedSize
                publishProgress(installedSize, partitionSize, partition)
            }
            runBlocking { delay(100) }
        }
        if (installationJob.isCancelled) {
            abort()
            remove()
            return
        }
        if (!closePartition()) {
            Log.e(tag, "Failed to install $partition partition")
            installationJob.cancel()
            abort()
            remove()
            onInstallationError(InstallationStep.ERROR_CREATE_PARTITION, partition)
            return
        }

        // Ensure a 100% mark is published.
        if (prevInstalledSize != partitionSize) {
            publishProgress(partitionSize, partitionSize, partition)
        }
        Log.d(
            tag,
            "Partition $partition installed, readOnly: $readOnly, partitionSize: $partitionSize",
        )
    }

    private fun installImage(
        partition: String,
        uncompressedSize: Long,
        inputStream: InputStream,
        readOnly: Boolean = true,
        displayLabel: String = partition,
    ) {
        val sis = SparseInputStream(
            BufferedInputStream(inputStream),
        )
        val partitionSize = if (sis.unsparseSize != -1L) sis.unsparseSize else uncompressedSize
        onCreatePartition(displayLabel)
        createNewPartition(partition, partitionSize, readOnly)
        onInstallationStepUpdate(InstallationStep.INSTALLING_ROOTED)
        SharedMemory.create("dsu_buffer_$partition", Constants.SHARED_MEM_SIZE)
            .use { sharedMemory ->
                MappedMemoryBuffer(sharedMemory.mapReadWrite()).use { mappedBuffer ->
                    val fdDup = getFdDup(sharedMemory)
                    setAshmem(fdDup, sharedMemory.size.toLong())
                    publishProgress(0L, partitionSize, displayLabel)
                    var installedSize: Long = 0
                    val readBuffer = ByteArray(sharedMemory.size)
                    val buffer = mappedBuffer.mBuffer
                    var numBytesRead: Int
                    while (0 < sis.read(readBuffer, 0, readBuffer.size)
                            .also { numBytesRead = it }
                    ) {
                        if (installationJob.isCancelled) {
                            return
                        }
                        buffer!!.position(0)
                        buffer.put(readBuffer, 0, numBytesRead)
                        submitFromAshmem(numBytesRead.toLong())
                        installedSize += numBytesRead.toLong()
                        publishProgress(installedSize, partitionSize, displayLabel)
                    }
                    publishProgress(partitionSize, partitionSize, displayLabel)
                }
            }

        if (installationJob.isCancelled) {
            abort()
            remove()
            return
        }
        if (!closePartition()) {
            Log.e(tag, "Failed to install $partition partition")
            installationJob.cancel()
            abort()
            remove()
            onInstallationError(InstallationStep.ERROR_CREATE_PARTITION, partition)
            return
        }
        Log.d(
            tag,
            "Partition $partition installed, readOnly: $readOnly, partitionSize: $partitionSize",
        )
    }

    private fun installStreamingZipUpdate(inputStream: InputStream): Boolean {
        val zis = ZipInputStream(inputStream)
        var entry: ZipEntry?
        while (zis.nextEntry.also { entry = it } != null) {
            val fileName = entry!!.name
            if (shouldInstallEntry(fileName)) {
                installImageFromAnEntry(entry!!, zis)
            } else {
                Log.d(tag, "$fileName installation is not supported, skip it.")
            }
            if (installationJob.isCancelled) {
                break
            }
        }
        return true
    }

    private fun installImageFromAnEntry(entry: ZipEntry, inputStream: InputStream) {
        val fileName = entry.name.substringAfterLast("/")
        Log.d(tag, "Installing: $fileName")
        val partitionName = fileName.substring(0, fileName.length - 4)
        val uncompressedSize = entry.size
        installImage(partitionName, uncompressedSize, inputStream)
    }

    private fun startInstallation() {
        PrivilegedProvider.getService().setDynProp()
        if (isInUse) {
            onInstallationError(InstallationStep.ERROR_ALREADY_RUNNING_DYN_OS, "")
            return
        }
        if (isInstalled) {
            onInstallationError(InstallationStep.ERROR_REQUIRES_DISCARD_DSU, "")
            return
        }
        if (userdataSize <= 0L) {
            Log.e(tag, "Refusing DSU install with non-positive userdataSize=$userdataSize")
            installationJob.cancel()
            onInstallationError(InstallationStep.ERROR_CREATE_PARTITION, "userdata")
            return
        }
        val extraKnownSize = when (dsuInstallation.type) {
            Type.MULTIPLE_IMAGES -> dsuInstallation.images.sumOf { maxOf(0L, it.fileSize) }
            Type.SINGLE_SYSTEM_IMAGE -> maxOf(0L, dsuInstallation.fileSize)
            else -> 0L
        }
        val availData = StatFs("/data").availableBytes
        val safetyRequired = userdataSize + extraKnownSize + 1024L * 1024L * 1024L
        if (availData < safetyRequired) {
            Log.e(tag, "Insufficient /data free space: avail=$availData need=$safetyRequired")
            installationJob.cancel()
            onInstallationError(InstallationStep.ERROR_NO_AVAIL_STORAGE, "")
            return
        }
        forceStopDSU()
        if (!startInstallation(Constants.DEFAULT_SLOT)) {
            Log.e(tag, "startInstallation(${Constants.DEFAULT_SLOT}) returned false")
            installationJob.cancel()
            abort()
            onInstallationError(InstallationStep.ERROR_CREATE_PARTITION, Constants.DEFAULT_SLOT)
            return
        }
        installWritablePartition("userdata", userdataSize)
        if (installationJob.isCancelled) {
            Log.e(tag, "Aborting DSU installation because userdata partition failed")
            abort()
            remove()
            return
        }
        when (dsuInstallation.type) {
            Type.SINGLE_SYSTEM_IMAGE -> {
                installImage(
                    "system",
                    dsuInstallation.fileSize,
                    dsuInstallation.uri,
                )
            }

            Type.MULTIPLE_IMAGES -> {
                installImages(dsuInstallation.images)
            }

            Type.DSU_PACKAGE -> {
                installStreamingZipUpdate(openInputStream(dsuInstallation.uri))
            }

            Type.URL -> {
                val url = URL(dsuInstallation.uri.toString())
                installStreamingZipUpdate(url.openStream())
            }

            else -> {}
        }
        if (!installationJob.isCancelled) {
            if (!finishInstallation()) {
                Log.e(tag, "finishInstallation() returned false")
                installationJob.cancel()
                remove()
                onInstallationError(InstallationStep.ERROR, "finishInstallation() failed")
                return
            }
            val backing = runCatching {
                PrivilegedProvider.getService().getDsuPartitions("")
            }.getOrDefault(emptyList())
            val inspection = DsuSafetyHelper.inspect(
                isInstalled = isInstalled,
                isInUse = isInUse,
                isEnabled = isEnabled,
                rawBackingPartitions = backing,
            )
            if (!inspection.isSafeToBoot) {
                val reason = inspection.safetyFailureReason()
                Log.e(tag, "DSU userdata safety verification failed: $reason")
                remove()
                DsuSafetyHelper.forceCleanupResidualDsu()
                installationJob.cancel()
                onInstallationError(InstallationStep.ERROR_UNSAFE_USERDATA, reason)
                return
            }
            Log.d(tag, "Installation finished successfully with verified userdata_gsi.")
            onInstallationSuccess()
        }
    }

    private fun installImages(images: List<ImagePartition>) {
        val supported = images.filter { isPartitionSupported(it.partitionName) }
        val total = supported.size
        for ((index, image) in supported.withIndex()) {
            val label = if (total > 1) "${index + 1}/$total ${image.partitionName}" else image.partitionName
            installImage(image.partitionName, image.fileSize, image.uri, label)
            if (installationJob.isCancelled) {
                remove()
                break
            }
        }
    }

    private fun installImage(
        partitionName: String,
        uncompressedSize: Long,
        uri: Uri,
        displayLabel: String = partitionName,
    ) {
        installImage(
            partition = partitionName,
            uncompressedSize = uncompressedSize,
            inputStream = openInputStream(uri),
            displayLabel = displayLabel,
        )
        if (installationJob.isCancelled) {
            remove()
        }
    }

    fun openInputStream(uri: Uri): InputStream {
        return application.contentResolver.openInputStream(uri)!!
    }

    fun createNewPartition(partition: String, partitionSize: Long, readOnly: Boolean) {
        val result = createPartition(partition, partitionSize, readOnly)
        if (result != IGsiService.INSTALL_OK) {
            Log.d(
                tag,
                "Failed to create $partition partition, error code: $result (check: IGsiService.INSTALL_*)",
            )
            installationJob.cancel()
            onInstallationError(InstallationStep.ERROR_CREATE_PARTITION, partition)
        }
    }

    override fun invoke() {
        startInstallation()
    }
}
