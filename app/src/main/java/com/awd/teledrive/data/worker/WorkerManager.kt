package com.awd.teledrive.data.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.awd.teledrive.data.secure.SecureSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TeleDriveWorkerManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val secureSettings: SecureSettings,
    private val settingsRepository: com.awd.teledrive.data.repository.SettingsRepository
) {
    fun scheduleBackup(enabled: Boolean) {
        try {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork("media_backup_worker")
                workManager.cancelUniqueWork("manual_backup_worker")
                return
            }

            val isWifiOnly = settingsRepository.isBackupWifiOnlyEnabled.value
            val networkType = if (isWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

            // No charging or battery-not-low requirement: Android may run this in
            // the background whenever the selected network constraint is met.
            val backupRequest = PeriodicWorkRequestBuilder<MediaBackupWorker>(1, TimeUnit.HOURS)
                .setInputData(
                    Data.Builder()
                        .putLong("scheduled_at", System.currentTimeMillis())
                        .build()
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(networkType)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .build()

            workManager.enqueueUniquePeriodicWork(
                "media_backup_worker",
                ExistingPeriodicWorkPolicy.UPDATE,
                backupRequest
            )
        } catch (e: Exception) {
            android.util.Log.e("TeleDriveWorkerManager", "Unable to schedule backup", e)
        }
    }

    fun triggerOneTimeBackup() {
        try {
            val isWifiOnly = settingsRepository.isBackupWifiOnlyEnabled.value
            val networkType = if (isWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

            val backupRequest = OneTimeWorkRequestBuilder<MediaBackupWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(networkType)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "manual_backup_worker",
                ExistingWorkPolicy.KEEP,
                backupRequest
            )
        } catch (e: Exception) {
            android.util.Log.e("TeleDriveWorkerManager", "Unable to start manual backup", e)
        }
    }

    fun scheduleCoreRefresh() {
        val refreshRequest = PeriodicWorkRequestBuilder<BackupWorker>(6, TimeUnit.HOURS)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "core_refresh_worker",
            ExistingPeriodicWorkPolicy.KEEP,
            refreshRequest
        )
    }

    fun getBackupWorkInfo(): kotlinx.coroutines.flow.Flow<List<WorkInfo>> {
        return WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("media_backup_worker")
    }

    fun getManualBackupWorkInfo(): kotlinx.coroutines.flow.Flow<List<WorkInfo>> {
        return WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("manual_backup_worker")
    }
}
