package dev.jdtech.jellyfin.utils

import android.content.Context
import dev.jdtech.jellyfin.database.ServerDatabaseDao
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * One-time fix-up for downloads completed by the pre-OkHttp (system
 * DownloadManager) builds, or by the early in-app worker builds that forgot to
 * strip the ".download" suffix.
 *
 * isDownloaded()/isDownloading() derive state purely from that suffix, so a
 * finished file whose DB path still ends in ".download" shows up as "downloading"
 * forever. For each such record we only migrate when the ".download" file itself
 * exists (i.e. the transfer actually finished); an in-flight in-app download
 * keeps its bytes in a ".part" file, so it is left alone.
 */
object LegacyDownloadMigrator {
    private const val PREFS = "findroid_migration"
    private const val KEY_SUFFIX_MIGRATION = "download_suffix_migrated_v1"
    private const val SUFFIX = ".download"

    suspend fun migrateIfNeeded(context: Context, database: ServerDatabaseDao) =
        withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_SUFFIX_MIGRATION, false)) return@withContext

            var count = 0
            try {
                for (source in database.getSourcesWithDownloadSuffix()) {
                    val completed = source.path.removeSuffix(SUFFIX)
                    val legacyFile = File(source.path)
                    val completedFile = File(completed)
                    // Only migrate if the completed ".download" file really exists.
                    if (legacyFile.exists() && completed != source.path) {
                        if (completedFile.exists()) completedFile.delete()
                        if (legacyFile.renameTo(completedFile)) {
                            database.setSourcePath(source.id, completed)
                            count++
                        } else {
                            Timber.w("Could not rename completed file: ${source.path}")
                        }
                    }
                }

                for (stream in database.getMediaStreamsWithDownloadSuffix()) {
                    val completed = stream.path.removeSuffix(SUFFIX)
                    val legacyFile = File(stream.path)
                    val completedFile = File(completed)
                    if (legacyFile.exists() && completed != stream.path) {
                        if (completedFile.exists()) completedFile.delete()
                        if (legacyFile.renameTo(completedFile)) {
                            database.setMediaStreamPath(stream.id, completed)
                            count++
                        } else {
                            Timber.w("Could not rename completed stream: ${stream.path}")
                        }
                    }
                }

                prefs.edit().putBoolean(KEY_SUFFIX_MIGRATION, true).apply()
                Timber.d("Legacy download suffix migration finished: $count record(s)")
            } catch (e: Exception) {
                // Don't mark as done on failure so it can be retried next launch.
                Timber.e(e, "Legacy download suffix migration failed")
            }
        }
}
