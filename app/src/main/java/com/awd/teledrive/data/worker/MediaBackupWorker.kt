package com.awd.teledrive.data.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.awd.teledrive.MainActivity
import com.awd.teledrive.R
import com.awd.teledrive.core.utils.FileUtils
import com.awd.teledrive.data.repository.DriveRepository
import com.awd.teledrive.data.repository.TransferRepository
import com.awd.teledrive.data.secure.SecureSettings
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest

/**
 * Resumable, foreground media backup.
 *
 * A file is recorded as backed up only after TDLib reports a terminal
 * Completed state. This prevents a queued SendMessage from being mistaken
 * for a completed cloud upload.
 */
class MediaBackupWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        private const val NOTIFICATION_ID = 101
        private const val CHANNEL_ID = "backup_channel"
        private const val COMPLETED_KEYS = "backup_completed_keys"
        private const val SKIPPED_KEYS = "backup_skipped_keys"
        private const val HISTORY_KEY = "backup_history"
        private const val MAX_HISTORY = 100
        private const val MAX_TRACKED_FILES = 5000
        private const val UPLOAD_TIMEOUT_MS = 30L * 60L * 1000L
        private const val SESSION_TIMEOUT_MS = 2L * 60L * 1000L
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MediaBackupWorkerEntryPoint {
        fun driveRepository(): DriveRepository
        fun transferRepository(): TransferRepository
        fun secureSettings(): SecureSettings
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            MediaBackupWorkerEntryPoint::class.java
        )
        val driveRepository = entryPoint.driveRepository()
        val transferRepository = entryPoint.transferRepository()
        val secureSettings = entryPoint.secureSettings()

        try {
            setForeground(createForegroundInfo("Preparing backup", 0, 0, 0, true))

            val backupFolders = secureSettings.getStringList("backup_folders")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

            if (backupFolders.isEmpty()) {
                recordHistory(secureSettings, "Skipped", "No backup folders selected")
                return@withContext Result.success()
            }

            // Wait briefly for the authenticated Telegram Saved Messages chat.
            val chatReady = withTimeoutOrNull(SESSION_TIMEOUT_MS) {
                driveRepository.getSavedMessagesChatIdFlow().first { it != 0L }
            } != null

            if (!chatReady) {
                recordHistory(secureSettings, "Waiting", "Telegram session is not ready")
                return@withContext Result.retry()
            }

            setForeground(createForegroundInfo("Scanning selected folders", 0, 0, 0, true))
            val readableFolders = backupFolders.filter { path ->
                val folder = File(path)
                folder.exists() && folder.isDirectory && folder.canRead() && folder.listFiles() != null
            }
            if (readableFolders.isEmpty()) {
                recordHistory(secureSettings, "Permission needed", "Selected folders are unavailable or not readable")
                return@withContext Result.retry()
            }
            if (readableFolders.size != backupFolders.size) {
                recordHistory(secureSettings, "Warning", "${backupFolders.size - readableFolders.size} selected folder(s) could not be read")
            }

            val lastBackupTime = secureSettings.getLong("last_backup_time", 0L)
            val completedKeys = secureSettings.getStringList(COMPLETED_KEYS).toMutableSet()
            val skippedKeys = secureSettings.getStringList(SKIPPED_KEYS).toMutableSet()
            val files = scanFolders(readableFolders)
                .filter { it.isFile && it.canRead() }
                .distinctBy { it.absolutePath }
                .sortedBy { it.lastModified() }
                .filter { file ->
                    file.lastModified() > lastBackupTime ||
                        fingerprint(file) in completedKeys ||
                        fingerprint(file) in skippedKeys
                }
                .filter { fingerprint(it) !in completedKeys && fingerprint(it) !in skippedKeys }

            if (files.isEmpty()) {
                secureSettings.saveLong("last_backup_time", System.currentTimeMillis())
                recordHistory(secureSettings, "Completed", "No new or changed files found")
                setForeground(createForegroundInfo("Backup is up to date", 0, 0, 0, false))
                return@withContext Result.success()
            }

            var uploaded = 0
            var failed = 0
            var skipped = 0
            var lastFailedName: String? = null

            files.forEachIndexed { index, file ->
                if (isStopped) return@withContext Result.retry()

                val current = index + 1
                val progress = workDataOf(
                    "progress" to ((uploaded + failed).toFloat() / files.size),
                    "fileName" to file.name,
                    "current" to current,
                    "total" to files.size,
                    "uploaded" to uploaded,
                    "failed" to failed
                )
                setProgress(progress)
                setForeground(createForegroundInfo(file.name, current, files.size, uploaded, false, failed))

                val fileKeyBeforeUpload = fingerprint(file)
                if (file.length() > FileUtils.MAX_FILE_SIZE) {
                    skipped++
                    skippedKeys.add(fileKeyBeforeUpload)
                    secureSettings.saveStringList(SKIPPED_KEYS, skippedKeys.toList().takeLast(MAX_TRACKED_FILES))
                    recordHistory(secureSettings, "Skipped", "${file.name} · over the automatic single-file size limit")
                    return@forEachIndexed
                }

                val uploadSucceeded = uploadAndAwait(file, driveRepository, transferRepository)

                if (uploadSucceeded) {
                    uploaded++
                    val key = fileKeyBeforeUpload
                    completedKeys.add(key)
                    secureSettings.saveStringList(
                        COMPLETED_KEYS,
                        completedKeys.toList().takeLast(MAX_TRACKED_FILES)
                    )
                    recordHistory(secureSettings, "Uploaded", file.name)
                } else {
                    failed++
                    lastFailedName = file.name
                    recordHistory(secureSettings, "Failed", file.name)
                }

                setProgress(
                    workDataOf(
                        "progress" to ((uploaded + failed).toFloat() / files.size),
                        "fileName" to file.name,
                        "current" to current,
                        "total" to files.size,
                        "uploaded" to uploaded,
                        "failed" to failed
                    )
                )
                setForeground(
                    createForegroundInfo(
                        if (uploadSucceeded) "Uploaded: ${file.name}" else "Failed: ${file.name}",
                        current,
                        files.size,
                        uploaded,
                        false,
                        failed
                    )
                )
            }

            if (failed > 0) {
                recordHistory(secureSettings, "Retry scheduled", lastFailedName ?: "$failed files failed")
                Result.retry()
            } else {
                secureSettings.saveLong("last_backup_time", System.currentTimeMillis())
                secureSettings.saveStringList(COMPLETED_KEYS, emptyList())
                secureSettings.saveStringList(SKIPPED_KEYS, emptyList())
                recordHistory(secureSettings, "Completed", "$uploaded files uploaded · $skipped skipped")
                setProgress(
                    workDataOf(
                        "progress" to 1f,
                        "current" to files.size,
                        "total" to files.size,
                        "uploaded" to uploaded,
                        "failed" to 0
                    )
                )
                Result.success()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            recordHistory(secureSettings, "Error", e.message ?: e.javaClass.simpleName)
            Result.retry()
        }
    }

    private suspend fun uploadAndAwait(
        file: File,
        driveRepository: DriveRepository,
        transferRepository: TransferRepository
    ): Boolean {
        driveRepository.uploadFile(file.absolutePath, file.name)

        // First observe a newly active transfer for this local file. Requiring an
        // active state avoids treating an old Completed row as a fresh upload.
        val started = withTimeoutOrNull(SESSION_TIMEOUT_MS) {
            transferRepository.transfers.first { transfers ->
                transfers.values.any { transfer ->
                    transfer.localPath == file.absolutePath &&
                        transfer.status != TransferRepository.Status.COMPLETED &&
                        transfer.status != TransferRepository.Status.FAILED &&
                        transfer.status != TransferRepository.Status.CANCELLED
                }
            }
        } ?: return false

        val terminal = withTimeoutOrNull(UPLOAD_TIMEOUT_MS) {
            transferRepository.transfers.first { transfers ->
                transfers.values.any { transfer ->
                    transfer.localPath == file.absolutePath &&
                        (transfer.status == TransferRepository.Status.COMPLETED ||
                            transfer.status == TransferRepository.Status.FAILED ||
                            transfer.status == TransferRepository.Status.CANCELLED ||
                            transfer.status.startsWith("Failed"))
                }
            }.values.firstOrNull { transfer ->
                transfer.localPath == file.absolutePath &&
                    (transfer.status == TransferRepository.Status.COMPLETED ||
                        transfer.status == TransferRepository.Status.FAILED ||
                        transfer.status == TransferRepository.Status.CANCELLED ||
                        transfer.status.startsWith("Failed"))
            }
        }

        return terminal?.status == TransferRepository.Status.COMPLETED
    }

    private fun createForegroundInfo(
        detail: String,
        current: Int,
        total: Int,
        uploaded: Int,
        indeterminate: Boolean,
        failed: Int = 0
    ): ForegroundInfo {
        createNotificationChannel()
        val openAppIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )

        val content = when {
            total == 0 -> detail
            else -> "$detail · $uploaded uploaded · $failed failed"
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(applicationContext.getString(R.string.auto_backup))
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(openAppIntent)
            .setOngoing(total > 0 || indeterminate)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(total, current.coerceAtMost(total), indeterminate)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Backup activity",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows live progress and results of automatic cloud backups"
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun scanFolders(folders: List<String>): List<File> {
        val result = mutableListOf<File>()
        folders.forEach { path ->
            val root = File(path)
            if (root.exists() && root.isDirectory && root.canRead()) {
                scanFolderRecursive(root, result)
            }
        }
        return result
    }

    private fun scanFolderRecursive(folder: File, result: MutableList<File>) {
        val children = folder.listFiles() ?: return
        children.forEach { file ->
            if (file.name.startsWith(".")) return@forEach
            if (file.isDirectory) {
                scanFolderRecursive(file, result)
            } else if (file.isFile && file.canRead()) {
                result.add(file)
            }
        }
    }

    private fun fingerprint(file: File): String {
        val raw = "${file.absolutePath}|\u0000|${file.length()}|\u0000|${file.lastModified()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun recordHistory(settings: SecureSettings, status: String, detail: String) {
        val entry = "${System.currentTimeMillis()}|${status.take(32)}|${detail.replace("|", " ").take(180)}"
        val history = settings.getStringList(HISTORY_KEY).toMutableList()
        history.add(entry)
        settings.saveStringList(HISTORY_KEY, history.takeLast(MAX_HISTORY))
    }
}
