package ahup

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Checks a built .ahup against a HOST APK the way the runtime will see it.
 *
 * The plugin bundles its own libraries, but a few classes are the host's (lifecycle / savedstate /
 * activity, kotlinx.serialization, parts of the Kotlin stdlib — see plugin/build.gradle.kts). So two
 * things must hold for every reference the plugin's dex makes to classes it does not define:
 *
 *   OK        resolvable in the host dex
 *   CLASS     owner class renamed / removed in the host (the host is R8-minified)
 *   TYPE      a type of the member descriptor renamed / removed in the host
 *   IDENTITY  resolvable, but the descriptor names a class the plugin ALSO ships: the host hands over
 *             its own copy, which is a different runtime type (IncompatibleClassChangeError)
 *   MEMBER    class survives but no method/field with that name+descriptor in its hierarchy
 *   BASE      a plugin class extends/implements something neither host nor plugin provides
 *
 * Members listed in UNSUPPORTED resolve by name but still cross the coroutine boundary and are
 * documented as not available to plugins; they are reported as warnings.
 *
 *   gradlew ahupAbiCheck -Pahup.hostApk=/path/to/ahutong-release.apk
 */
abstract class AhupAbiCheckTask : DefaultTask() {

    @get:InputFile abstract val ahupFile: RegularFileProperty
    @get:Optional @get:InputFile abstract val hostApk: RegularFileProperty
    @get:OutputFile abstract val reportFile: RegularFileProperty

    @TaskAction
    fun check() {
        if (!hostApk.isPresent) {
            throw GradleException("Pass the host APK: gradlew ahupAbiCheck -Pahup.hostApk=/path/to/ahutong-release.apk")
        }
        val ahup = ahupFile.get().asFile
        val host = hostApk.get().asFile
        val report = StringBuilder()

        // ---- plugin side
        val defined = HashSet<String>()
        val pluginClasses = HashMap<String, Dex.Cls>()
        val methodRefs = HashSet<Triple<String, String, String>>()
        val fieldRefs = HashSet<Triple<String, String, String>>()
        val typeRefs = HashSet<String>()
        val pluginApkBytes = ZipFile(ahup).use { z -> z.getInputStream(z.getEntry("plugin.apk")).use { it.readBytes() } }
        ZipFile(writeTemp(pluginApkBytes)).use { z ->
            for (name in z.entryNames()) {
                if (!Regex("classes\\d*\\.dex").matches(name)) continue
                val dex = Dex(z.getInputStream(z.getEntry(name)).use { it.readBytes() })
                defined += dex.classes.keys
                pluginClasses += dex.classes
                methodRefs += dex.methodIds
                fieldRefs += dex.fieldIds
                typeRefs += dex.typeNames
            }
        }

        // ---- host side
        val hostClasses = HashMap<String, Dex.Cls>()
        ZipFile(host).use { z ->
            for (name in z.entryNames()) {
                if (!Regex("classes\\d*\\.dex").matches(name)) continue
                hostClasses += Dex(z.getInputStream(z.getEntry(name)).use { it.readBytes() }).classes
            }
        }

        val failures = ArrayList<Triple<String, String, String?>>()   // kind, expr, detail
        val warnings = ArrayList<String>()

        val byOwner = compareBy(Triple<String, String, String>::first, Triple<String, String, String>::second, Triple<String, String, String>::third)
        for ((owner, name, proto) in methodRefs.sortedWith(byOwner)) {
            if (owner in defined || isBoot(owner)) continue
            if (UNSUPPORTED.contains("$owner|$name")) {
                warnings += "${javaType(owner)}.$name$proto"
                continue
            }
            val types = protoTypes(proto)
            val bad = types.firstOrNull { !isBoot(it) && it.stripArrays() !in hostClasses }
            if (bad != null) {
                failures += Triple("TYPE", "${javaType(owner)}.$name$proto", javaType(bad))
                continue
            }
            val clash = types.filter {
                it.stripArrays() in defined && !isShared(it) && !it.endsWith("kotlin/jvm/internal/DefaultConstructorMarker;")
            }
            if (clash.isNotEmpty()) {
                failures += Triple("IDENTITY", "${javaType(owner)}.$name$proto", clash.joinToString(", ") { javaType(it) })
                continue
            }
            val st = resolve(hostClasses, owner, name to proto, true)
            if (st != "OK") failures += Triple(st, "${javaType(owner)}.$name$proto", null)
        }
        for ((owner, name, type) in fieldRefs.sortedWith(byOwner)) {
            if (owner in defined || isBoot(owner)) continue
            if (!isBoot(type) && type.stripArrays() !in hostClasses) {
                failures += Triple("TYPE", "${javaType(owner)}.$name : ${javaType(type)}", javaType(type))
                continue
            }
            if (type.stripArrays() in defined && !isShared(type)) {
                failures += Triple("IDENTITY", "${javaType(owner)}.$name : ${javaType(type)}", javaType(type))
                continue
            }
            val st = resolve(hostClasses, owner, name to type, false)
            if (st != "OK") failures += Triple(st, "${javaType(owner)}.$name", null)
        }
        val unloadable = ArrayList<Pair<String, String>>()
        for ((desc, info) in pluginClasses) {
            for (sup in info.supers) {
                if (!isBoot(sup) && sup !in hostClasses && sup !in defined) unloadable += desc to sup
            }
        }
        // A packaged copy of a host-owned class is a second runtime type (declared interfaces of plugin
        // classes are linked from the plugin's own dex); R8 may have renamed it, so this only catches
        // survivors that kept their name — the exclusion block in build.gradle.kts is the real guard.
        // A plugin class that implements/extends a host type but lacks one of its abstract members: R8
        // drops such methods when the host class is not on its library classpath (AbstractMethodError).
        var abstractMissing = 0
        for ((desc, info) in pluginClasses) {
            if (info.isAbstractClass) continue
            for (sup in info.supers) {
                if (sup in defined || isBoot(sup) || sup !in hostClasses) continue
                for (m in abstractMembers(hostClasses, sup)) {
                    if (hasImplementation(pluginClasses, hostClasses, desc, m)) continue
                    val expr = "${javaType(desc)} does not implement ${javaType(sup)}.${m.first}${m.second}"
                    // A member whose signature names a host class R8 renamed (no package left) can never be
                    // implemented by original name: that is the host's gap, not the plugin's.
                    val hostGap = protoTypes(m.second).any { t -> val n = nameOf(t); !isBoot(t) && !n.contains('/') }
                    if (hostGap) warnings += "host gap: $expr"
                    else { failures += Triple("ABSTRACT", "$expr (R8 dropped it — host library missing from -libraryjars?)", null); abstractMissing++ }
                }
            }
        }
        for (desc in defined.sorted()) {
            if (isShared(desc)) {
                failures += Triple("BOUNDARY", "plugin packages host-owned class ${javaType(desc)}", null)
            }
        }
        val missing = typeRefs.filter { it !in defined && !isBoot(it) && !it.startsWith("[") && it !in hostClasses }
            .filter { t -> HARMLESS.none { t.startsWith(it) } }.sorted()

        report.appendLine("${ahup.name}  (host: ${host.name}, ${hostClasses.size} classes)")
        report.appendLine("external refs: ${methodRefs.count { it.first !in defined && !isBoot(it.first) }} methods, " +
            "${fieldRefs.count { it.first !in defined && !isBoot(it.first) }} fields -> failures: ${failures.size}")
        report.appendLine("missing classes named by the plugin: ${missing.size}")
        missing.take(40).forEach { report.appendLine("    - ${javaType(it)}") }
        report.appendLine("plugin classes whose superclass/interface is missing (cannot load): ${unloadable.size}")
        unloadable.take(40).forEach { (d, s) -> report.appendLine("    - ${javaType(d)}  (needs ${javaType(s)})") }
        report.appendLine("documented-unsupported host members referenced (warning): ${warnings.size}")
        warnings.forEach { report.appendLine("    - $it") }
        report.appendLine("failing references:")
        failures.forEach { (kind, expr, detail) ->
            report.appendLine("    ${kind.padEnd(8)} $expr${detail?.let { "  [clash/needs: $it]" } ?: ""}")
        }
        reportFile.get().asFile.apply { parentFile.mkdirs() }.writeText(report.toString())

        logger.lifecycle(report.toString().lineSequence().take(6).joinToString("\n"))
        logger.lifecycle("full report: ${reportFile.get().asFile}")
        if (failures.isNotEmpty() || unloadable.isNotEmpty()) {
            throw GradleException(
                "ABI check FAILED: ${failures.size} failing references, ${unloadable.size} unloadable classes. " +
                    "The plugin calls host members that the host does not provide under that name " +
                    "(see the report; PLUGIN-DEV-GUIDE.md §7)."
            )
        }
        logger.lifecycle("ABI check PASSED (${warnings.size} documented-unsupported member(s) referenced, none executed unless you call them)")
    }

    private fun writeTemp(bytes: ByteArray): java.io.File =
        java.io.File.createTempFile("plugin", ".apk").apply { deleteOnExit(); writeBytes(bytes) }

    private fun ZipFile.entryNames(): List<String> = entries().asSequence().map { it.name }.toList()

    // ---------------------------------------------------------------- resolution

    /** ART-style lookup: the class itself, then superclasses and superinterfaces (breadth first). */
    private fun resolve(classes: Map<String, Dex.Cls>, owner: String, want: Pair<String, String>, method: Boolean): String {
        if (owner.startsWith("[")) return "OK"                       // array members come from java.lang.Object
        val seen = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue += owner
        while (queue.isNotEmpty()) {
            val d = queue.removeFirst()
            if (!seen.add(d) || isBoot(d)) continue
            val info = classes[d] ?: return if (d == owner) "CLASS" else "CLASS_SUPER"
            val pool = if (method) info.methods else info.fields
            if (want in pool) return "OK"
            if (info.supers.any { isBoot(it) }) return "OK"         // inherited from the framework: outside R8's reach
            queue += info.supers
        }
        return "MEMBER"
    }

    /** Members declared without a body anywhere in the host hierarchy of [start]. */
    private fun abstractMembers(classes: Map<String, Dex.Cls>, start: String): Set<Pair<String, String>> {
        val out = HashSet<Pair<String, String>>()
        val seen = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue += start
        while (queue.isNotEmpty()) {
            val d = queue.removeFirst()
            if (!seen.add(d) || isBoot(d)) continue
            val c = classes[d] ?: continue
            for (m in c.methods) if (m !in c.bodies) out += m
            queue += c.supers
        }
        return out
    }

    private fun hasImplementation(plugin: Map<String, Dex.Cls>, host: Map<String, Dex.Cls>, start: String, want: Pair<String, String>): Boolean {
        val seen = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue += start
        while (queue.isNotEmpty()) {
            val d = queue.removeFirst()
            if (!seen.add(d) || isBoot(d)) continue
            val c = plugin[d] ?: host[d] ?: continue
            if (want in c.bodies) return true
            queue += c.supers
        }
        return false
    }

    private val TYPE_TOKEN = Regex("\\[*L[^;]+;|\\[*[JIZVFDBSC]")

    private fun protoTypes(proto: String): List<String> =
        TYPE_TOKEN.findAll(proto.substring(1, proto.lastIndexOf(')'))).map { it.value }.toList() +
            listOf(proto.substring(proto.lastIndexOf(')') + 1))

    private fun String.stripArrays(): String = dropWhile { it == '[' }

    private val PRIM = setOf("J", "I", "Z", "V", "F", "D", "B", "S", "C")

    private fun isBoot(desc: String): Boolean {
        val d = desc.stripArrays()
        return d in PRIM || BOOT.any { d.startsWith("L$it") }
    }

    private fun javaType(desc: String): String {
        val prim = mapOf("J" to "long", "I" to "int", "Z" to "boolean", "V" to "void", "F" to "float",
            "D" to "double", "B" to "byte", "S" to "short", "C" to "char")
        var d = desc
        var dims = 0
        while (d.startsWith("[")) { dims++; d = d.substring(1) }
        val base = prim[d] ?: d.substring(1, d.length - 1).replace('/', '.')
        return base + "[]".repeat(dims)
    }

    companion object {
        private val BOOT = listOf("java/", "javax/", "android/", "dalvik/", "org/json/", "org/xmlpull/", "org/xml/sax/",
            "org/w3c/dom/", "libcore/", "sun/", "kotlin/coroutines/jvm/internal/", "org/bouncycastle/")

        private val HARMLESS = listOf("Landroidx/compose/runtime/Composable", "Landroidx/compose/runtime/ComposableTarget",
            "Landroidx/compose/runtime/internal/StabilityInferred", "Ldalvik/annotation/", "Lkotlin/Metadata;",
            "Lkotlin/jvm/internal/SourceDebugExtension;", "Landroidx/compose/runtime/Noting")

        /** Owned by the host under its original name; a plugin must never define these. */
        private val BOUNDARY = listOf("androidx/lifecycle/", "androidx/savedstate/", "androidx/activity/", "kotlinx/serialization/",
            "kotlin/jvm/functions/", "kotlin/coroutines/", "kotlin/reflect/K", "kotlin/properties/", "com/ahu/ahutong/core/plugin/")

        /** Compose glue inside those packages belongs to the plugin's own Compose. */
        private val GLUE = listOf("androidx/lifecycle/compose/", "androidx/lifecycle/runtime/compose/",
            "androidx/lifecycle/viewmodel/compose/", "androidx/savedstate/compose/", "androidx/activity/compose/")

        private val TOP_LEVEL_KOTLIN = Regex("kotlin/[^/]+")

        private fun nameOf(desc: String): String {
            val d = desc.stripArraysSafe()
            return if (d.startsWith("L") && d.endsWith(";")) d.substring(1, d.length - 1) else d
        }

        private fun String.stripArraysSafe(): String = dropWhile { it == '[' }

        fun isShared(desc: String): Boolean {
            val n = nameOf(desc)
            if (GLUE.any { n.startsWith(it) }) return false
            return BOUNDARY.any { n.startsWith(it) } || (n.startsWith("kotlin/") && TOP_LEVEL_KOTLIN.matches(n))
        }

        /** Resolve by name, but hand coroutines across the loader boundary: documented as unavailable. */
        private val UNSUPPORTED = setOf(
            "Landroidx/lifecycle/Lifecycle;|getCurrentStateFlow",
            "Landroidx/lifecycle/RepeatOnLifecycleKt;|repeatOnLifecycle",
            "Landroidx/lifecycle/WithLifecycleStateKt;|withStateAtLeast",
            "Landroidx/lifecycle/WithLifecycleStateKt;|withStateAtLeastUnchecked",
            "Landroidx/lifecycle/LifecycleOwnerKt;|getLifecycleScope",
            "Landroidx/lifecycle/ViewModelKt;|getViewModelScope",
            "Landroidx/lifecycle/LifecycleKt;|getCoroutineScope",
            "Landroidx/activity/result/ActivityResultLauncher;|launch",
        )
    }
}

/** Minimal dex reader: class definitions with their supers / members, plus the raw reference tables. */
internal class Dex(private val buf: ByteArray) {
    class Cls(val supers: List<String>, val methods: Set<Pair<String, String>>, val fields: Set<Pair<String, String>>,
             val bodies: Set<Pair<String, String>>, val isAbstractClass: Boolean)

    private fun u32(off: Int) = (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8) or
        ((buf[off + 2].toInt() and 0xFF) shl 16) or ((buf[off + 3].toInt() and 0xFF) shl 24)
    private fun u16(off: Int) = (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun uleb(off: Int): Pair<Int, Int> {
        var result = 0
        var shift = 0
        var pos = off
        while (true) {
            val b = buf[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            if (b < 0x80) return result to pos
            shift += 7
        }
    }

    private val strings: Array<String>
    val typeNames: Array<String>
    val fieldIds: List<Triple<String, String, String>>
    val methodIds: List<Triple<String, String, String>>
    val classes: Map<String, Cls>

    init {
        val (ssize, soff) = u32(0x38) to u32(0x3C)
        strings = Array(ssize) { i ->
            val (_, start) = uleb(u32(soff + 4 * i))
            var end = start
            while (buf[end].toInt() != 0) end++
            String(buf, start, end - start, Charsets.UTF_8)
        }
        val (tsize, toff) = u32(0x40) to u32(0x44)
        typeNames = Array(tsize) { strings[u32(toff + 4 * it)] }
        val (psize, poff) = u32(0x48) to u32(0x4C)
        val protos = Array(psize) { i ->
            val base = poff + 12 * i
            val ret = typeNames[u32(base + 4)]
            val paramsOff = u32(base + 8)
            val sb = StringBuilder("(")
            if (paramsOff != 0) {
                val n = u32(paramsOff)
                for (k in 0 until n) sb.append(typeNames[u16(paramsOff + 4 + 2 * k)])
            }
            sb.append(")").append(ret).toString()
        }
        val (fsize, foff) = u32(0x50) to u32(0x54)
        fieldIds = (0 until fsize).map { i ->
            val base = foff + 8 * i
            Triple(typeNames[u16(base)], strings[u32(base + 4)], typeNames[u16(base + 2)])
        }
        val (msize, moff) = u32(0x58) to u32(0x5C)
        methodIds = (0 until msize).map { i ->
            val base = moff + 8 * i
            Triple(typeNames[u16(base)], strings[u32(base + 4)], protos[u16(base + 2)])
        }
        val (csize, coff) = u32(0x60) to u32(0x64)
        val map = HashMap<String, Cls>()
        for (i in 0 until csize) {
            val base = coff + 32 * i
            val desc = typeNames[u32(base)]
            val access = u32(base + 4)
            val superIdx = u32(base + 8)
            val ifacesOff = u32(base + 12)
            val dataOff = u32(base + 24)
            val supers = ArrayList<String>()
            if (superIdx != -1) supers += typeNames[superIdx]
            if (ifacesOff != 0) {
                val n = u32(ifacesOff)
                for (k in 0 until n) supers += typeNames[u16(ifacesOff + 4 + 2 * k)]
            }
            val methods = HashSet<Pair<String, String>>()
            val bodies = HashSet<Pair<String, String>>()
            val fields = HashSet<Pair<String, String>>()
            if (dataOff != 0) {
                var pos = dataOff
                val counts = IntArray(4)
                for (k in 0 until 4) { val (v, p) = uleb(pos); counts[k] = v; pos = p }
                for (count in intArrayOf(counts[0], counts[1])) {          // static and instance lists: separate diffs
                    var fieldIdx = 0
                    for (k in 0 until count) {
                        val (d, p1) = uleb(pos); pos = p1
                        val (_, p2) = uleb(pos); pos = p2
                        fieldIdx += d
                        val f = fieldIds[fieldIdx]
                        fields += f.second to f.third
                    }
                }
                for (count in intArrayOf(counts[2], counts[3])) {
                    var methodIdx = 0
                    for (k in 0 until count) {
                        val (d, p1) = uleb(pos); pos = p1
                        val (_, p2) = uleb(pos); pos = p2
                        val (code, p3) = uleb(pos); pos = p3
                        methodIdx += d
                        val m = methodIds[methodIdx]
                        methods += m.second to m.third
                        if (code != 0) bodies += m.second to m.third
                    }
                }
            }
            map[desc] = Cls(supers, methods, fields, bodies, (access and 0x400) != 0 || (access and 0x200) != 0)
        }
        classes = map
    }
}
