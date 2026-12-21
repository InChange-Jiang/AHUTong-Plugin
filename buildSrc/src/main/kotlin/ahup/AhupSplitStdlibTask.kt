package ahup

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Splits the Kotlin stdlib jar in two.
 *
 * HOST_OWNED are the classes the host keeps under their original names because its own public
 * signatures hand them across to plugins (function interfaces, Continuation, KClass/KType, property
 * delegates, top-level kotlin.* types). A plugin must not define them: ART links a plugin class's
 * declared interfaces from the plugin's own dex, so a bundled copy is a different runtime type from
 * the host's and the plugin dies on the first lambda.
 *
 * Everything else is bundled normally. The host-owned half goes on the compile/R8 classpath as
 * compileOnly so the compiler and R8 know those types without packaging them.
 */
abstract class AhupSplitStdlibTask : DefaultTask() {

    @get:InputFile abstract val stdlibJar: RegularFileProperty
    @get:OutputFile abstract val bundledJar: RegularFileProperty
    @get:OutputFile abstract val hostOwnedJar: RegularFileProperty

    @TaskAction
    fun split() {
        var bundled = 0
        var ownedCount = 0
        ZipFile(stdlibJar.get().asFile).use { src ->
            ZipOutputStream(bundledJar.get().asFile.outputStream().buffered()).use { outBundled ->
                ZipOutputStream(hostOwnedJar.get().asFile.outputStream().buffered()).use { outOwned ->
                    val entries = src.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (e.isDirectory) continue
                        val bytes = src.getInputStream(e).use { it.readBytes() }
                        val hostOwned = isHostOwned(e.name)
                        val target = if (hostOwned) outOwned else outBundled
                        target.putNextEntry(ZipEntry(e.name).apply { time = 0 })
                        target.write(bytes)
                        target.closeEntry()
                        if (hostOwned) ownedCount++ else bundled++
                    }
                }
            }
        }
        logger.lifecycle("stdlib split: $bundled classes bundled, $ownedCount host-owned (compileOnly)")
    }

    private fun isHostOwned(entryName: String): Boolean {
        if (!entryName.endsWith(".class")) return false          // META-INF/*.kotlin_module etc. stay with the bundle
        val n = entryName.removeSuffix(".class")
        val pkg = n.substringBeforeLast('/', "")
        val simple = n.substringAfterLast('/')
        return pkg == "kotlin" ||
            pkg.startsWith("kotlin/jvm/functions") ||
            pkg.startsWith("kotlin/coroutines") ||
            pkg.startsWith("kotlin/properties") ||
            (pkg == "kotlin/reflect" && simple.startsWith("K"))
    }
}
