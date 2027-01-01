package app.getknit.knit.testutil

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import kotlinx.coroutines.CoroutineScope
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path.Companion.toPath
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * A DataStore for JVM unit tests on Windows. AndroidX DataStore 1.3.0's tmp→target `atomicMove`
 * does not pass `REPLACE_EXISTING`, so a second write to the same file always fails with
 * "Unable to rename … multiple instances of DataStore" on Windows (Linux `rename(2)` replaces
 * atomically and never shows it). This storage gives Windows the Linux behavior; production code
 * is untouched.
 */
fun windowsSafePreferencesDataStore(
    scope: CoroutineScope,
    file: File,
): DataStore<Preferences> {
    val replaceFriendly =
        object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(
                source: okio.Path,
                target: okio.Path,
            ) {
                try {
                    Files.move(
                        java.nio.file.Path.of(source.toString()),
                        java.nio.file.Path.of(target.toString()),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        java.nio.file.Path.of(source.toString()),
                        java.nio.file.Path.of(target.toString()),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
        }
    return PreferenceDataStoreFactory.create(
        storage = OkioStorage(replaceFriendly, PreferencesSerializer) { file.absolutePath.toPath() },
        scope = scope,
    )
}
