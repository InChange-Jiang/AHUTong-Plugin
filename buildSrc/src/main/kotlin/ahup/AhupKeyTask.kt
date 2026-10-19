package ahup

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Creates the plugin's self-signed key on first use, so a fresh checkout
 * builds without any manual keytool step.
 */
abstract class AhupKeyTask : DefaultTask() {

    @get:Input abstract val pluginId: Property<String>
    @get:Input abstract val storePass: Property<String>
    @get:Internal abstract val keystoreFile: RegularFileProperty

    @TaskAction
    fun ensure() {
        val file = keystoreFile.get().asFile
        if (file.isFile) return
        file.parentFile.mkdirs()

        val binDir = File(System.getProperty("java.home"), "bin")
        val keytool = listOf("keytool", "keytool.exe")
            .map { File(binDir, it) }
            .firstOrNull { it.isFile }
            ?.absolutePath
            ?: "keytool"

        val id = pluginId.get()
        val process = ProcessBuilder(
            keytool, "-genkeypair",
            "-keystore", file.absolutePath,
            "-storetype", "PKCS12",
            "-alias", id,
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "10000",
            "-storepass", storePass.get(),
            "-keypass", storePass.get(),
            "-dname", "CN=$id,O=AHUTong Plugin Dev,C=CN"
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) {
            throw GradleException(
                "Failed to generate signing key with keytool (JDK 17+ required).\n$output"
            )
        }
        logger.lifecycle("generated signing key: ${file.absolutePath}")
    }
}
