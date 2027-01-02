package app.getknit.knit.crash

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class FileProviderDiagTest {
    @Test
    fun diagnose() {
        val out = StringBuilder()
        fun log(s: String) {
            out.appendLine(s)
            println(s)
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dest = File(context.cacheDir, "crash/x.log")
        dest.parentFile?.mkdirs()
        dest.writeText("x")
        val authority = "${context.packageName}.fileprovider"
        log("cacheDir=${context.cacheDir} canonical=${context.cacheDir.canonicalPath}")
        log("dest=${dest.canonicalPath}")
        val pi = context.packageManager.resolveContentProvider(authority, 0)
        log("providerInfo=$pi metaData=${pi?.metaData}")
        try {
            val uri = FileProvider.getUriForFile(context, authority, dest)
            log("uri=$uri")
        } catch (e: Throwable) {
            log("threw: $e")
        }
        try {
            val f = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            val map = f.get(null) as Map<*, *>
            log("sCache keys=${map.keys}")
            for ((k, v) in map) {
                log("strategy[$k] class=${v?.javaClass?.name}")
                val vv = v ?: continue
                val mf = runCatching { vv.javaClass.getDeclaredField("mRoots").apply { isAccessible = true }.get(vv) as Map<*, *> }.getOrNull()
                if (mf != null) {
                    for ((name, file) in mf) {
                        val ff = file as File
                        log("root '$name' => raw=${ff.path} canonical=${ff.canonicalPath}")
                    }
                }
            }
        } catch (e: Throwable) {
            log("reflection failed: $e")
        }
        File(System.getProperty("java.io.tmpdir"), "fpdiag.txt").writeText(out.toString())
    }
}
