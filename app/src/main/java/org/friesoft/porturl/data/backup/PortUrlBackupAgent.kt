package org.friesoft.porturl.data.backup

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.os.ParcelFileDescriptor
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.friesoft.porturl.data.auth.RestoreCredentialManager

/**
 * Tier 1 background Restore Credentials agent.
 *
 * Paired with {@code android:allowBackup="true"} and {@code android:fullBackupOnly="true"} in
 * AndroidManifest.xml so Android Auto Backup continues backing up files according to
 * {@code data_extraction_rules.xml}, while [onRestoreFinished] runs silently during device setup
 * right after app data is restored.
 */
class PortUrlBackupAgent : BackupAgent() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    fun interface BackupAgentEntryPoint {
        fun restoreCredentialManager(): RestoreCredentialManager
    }

    override fun onBackup(
        oldState: ParcelFileDescriptor?,
        data: BackupDataOutput?,
        newState: ParcelFileDescriptor?
    ) {
        // Unused: android:fullBackupOnly="true" delegates file backups to Auto Backup.
    }

    override fun onRestore(
        data: BackupDataInput?,
        appVersionCode: Int,
        newState: ParcelFileDescriptor?
    ) {
        // Unused: android:fullBackupOnly="true" restores files before invoking onRestoreFinished().
    }

    override fun onRestoreFinished() {
        super.onRestoreFinished()
        try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                BackupAgentEntryPoint::class.java
            )
            val restoreCredentialManager = entryPoint.restoreCredentialManager()
            // Must execute synchronously because Android may terminate the BackupAgent process
            // as soon as onRestoreFinished() returns.
            runBlocking(Dispatchers.IO) {
                val restored = withTimeoutOrNull(RESTORE_TIMEOUT_MS) {
                    restoreCredentialManager.attemptRestoreSignIn()
                }
                Log.i(TAG, "Tier 1 background Restore Credentials finished: restored=$restored")
            }
        } catch (e: Exception) {
            // Tier 2 foreground fallback in AuthViewModel / launcher Activity will handle retry.
            Log.w(TAG, "Tier 1 background Restore Credentials failed; will retry on app launch", e)
        }
    }

    companion object {
        private const val TAG = "PortUrlBackupAgent"
        private const val RESTORE_TIMEOUT_MS = 15_000L
    }
}
