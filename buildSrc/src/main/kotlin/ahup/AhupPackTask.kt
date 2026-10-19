package ahup

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packs the plugin's unsigned release APK into a signed .ahup v3 package.
 *
 * Payload = apk + icon + "id\nversion\nentryClass" (UTF-8); the host verifies
 * SHA-256(payload) with SHA256withRSA against signerCert/signerFingerprint.
 */
abstract class AhupPackTask : DefaultTask() {

    @get:InputFile abstract val apkFile: RegularFileProperty
    @get:InputFile abstract val iconFile: RegularFileProperty
    @get:InputFile abstract val metaFile: RegularFileProperty
    @get:InputFile abstract val keystoreFile: RegularFileProperty
    @get:Input abstract val storePass: Property<String>
    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction
    fun pack() {
        val apk = apkFile.get().asFile.readBytes()
        val icon = iconFile.get().asFile.readBytes()
        val meta = metaFile.get().asFile.readText(Charsets.UTF_8)
        val pass = storePass.get().toCharArray()

        val keyStore = KeyStore.getInstance("PKCS12")
        keystoreFile.get().asFile.inputStream().use { keyStore.load(it, pass) }
        val alias = keyStore.aliases().nextElement()
        val privateKey = keyStore.getKey(alias, pass) as PrivateKey
        val cert = keyStore.getCertificate(alias) as X509Certificate

        val id = field(meta, "id")
        val version = field(meta, "version")
        val entry = field(meta, "entryClass")

        val payload = apk + icon + "$id\n$version\n$entry".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(payload)
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(digest)
            sign()
        }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString("") { "%02x".format(it) }
        val certB64 = Base64.getEncoder().encodeToString(cert.encoded)

        val manifest = meta
            .replace("__SIGNATURE__", Base64.getEncoder().encodeToString(signature))
            .replace("__FINGERPRINT__", fingerprint)
            .replace("__CERT__", certB64)

        val out = outputFile.get().asFile
        out.parentFile.mkdirs()
        ZipOutputStream(out.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("manifest.json", manifest.toByteArray(Charsets.UTF_8))
            put("plugin.apk", apk)
            put("icon.png", icon)
        }
        logger.lifecycle("AHUP  ${out.absolutePath}  (${out.length()} bytes)")
        logger.lifecycle("signer fingerprint = $fingerprint")
    }

    private fun field(json: String, name: String): String {
        val marker = "\"$name\""
        val at = json.indexOf(marker)
        require(at >= 0) { "ahup.json 缺少字段 $name" }
        val colon = json.indexOf(':', at + marker.length)
        val start = json.indexOf('"', colon + 1)
        val end = json.indexOf('"', start + 1)
        return json.substring(start + 1, end)
    }
}
