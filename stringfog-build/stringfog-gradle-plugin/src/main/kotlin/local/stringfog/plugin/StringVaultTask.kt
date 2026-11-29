package local.stringfog.plugin

import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * Transforms AGP ScopedArtifact.CLASSES into an encrypted JAR using either
 * [EncryptionMode.PACKED] or [EncryptionMode.BYTECODE].
 */
@DisableCachingByDefault(because = "Generates fresh per-build cipher keys and randomized vault symbols")
abstract class StringVaultTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val allJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val allDirectories: ListProperty<Directory>

    @get:Input
    abstract val mode: Property<EncryptionMode>

    @get:Input
    abstract val packages: ListProperty<String>

    @get:Input
    abstract val vaultPackage: Property<String>

    @get:Input
    abstract val minLength: Property<Int>

    @get:Input
    abstract val randomizeNames: Property<Boolean>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun transform() {
        val outFile = output.get().asFile
        outFile.parentFile?.mkdirs()

        val random = SecureRandom()
        val pkgPath = vaultPackage.get().trim('.').replace('.', '/')
        val vaultSimpleName = if (randomizeNames.get()) {
            "Sv" + Integer.toHexString(random.nextInt()).padStart(8, '0')
        } else {
            "StringVault"
        }
        val decryptMethodName = if (randomizeNames.get()) {
            val c = ('a' + random.nextInt(26))
            val suffix = Integer.toHexString(random.nextInt(0xFFF))
            "$c$suffix"
        } else {
            "d"
        }
        val vaultInternalName = if (pkgPath.isEmpty()) vaultSimpleName else "$pkgPath/$vaultSimpleName"

        val selectedMode = mode.get()
        val idCipher = ChaCha20Codec.IdCipher(random)
        val keyMaterial = ChaCha20Codec.generateKeyMaterial(random)
        val emitter: StringEmitter = when (selectedMode) {
            EncryptionMode.PACKED -> PackedStringEmitter(idCipher, vaultInternalName, decryptMethodName)
            EncryptionMode.BYTECODE -> InlineBytecodeEmitter(keyMaterial, vaultInternalName, decryptMethodName, random)
        }

        val targetPackages = packages.get()
        val minLen = minLength.get()
        val writtenEntries = HashSet<String>()

        JarOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { jos ->
            for (dir in allDirectories.get()) {
                val root = dir.asFile
                if (!root.exists()) continue
                root.walkTopDown()
                    .filter { it.isFile }
                    .forEach { file ->
                        val rel = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/')
                        processEntry(
                            entryName = rel,
                            bytesProvider = { file.readBytes() },
                            jos = jos,
                            writtenEntries = writtenEntries,
                            targetPackages = targetPackages,
                            emitter = emitter,
                            vaultInternalName = vaultInternalName,
                            minLen = minLen
                        )
                    }
            }

            for (jarReg in allJars.get()) {
                val jarFileObj = jarReg.asFile
                if (!jarFileObj.isFile) continue
                JarFile(jarFileObj).use { jf ->
                    val entries = jf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        processEntry(
                            entryName = entry.name,
                            bytesProvider = { jf.getInputStream(entry).use { it.readBytes() } },
                            jos = jos,
                            writtenEntries = writtenEntries,
                            targetPackages = targetPackages,
                            emitter = emitter,
                            vaultInternalName = vaultInternalName,
                            minLen = minLen
                        )
                    }
                }
            }

            if (emitter.hasEncryptedStrings) {
                val vaultBytes = when (emitter) {
                    is PackedStringEmitter -> {
                        val spec = ChaCha20Codec.buildVaultSpec(
                            strings = emitter.snapshot(),
                            random = random,
                            idCipher = idCipher,
                            keyMaterial = keyMaterial
                        )
                        VaultClassGenerator.generate(vaultInternalName, decryptMethodName, spec)
                    }
                    is InlineBytecodeEmitter -> {
                        VaultClassGenerator.generateInline(vaultInternalName, decryptMethodName, keyMaterial)
                    }
                    else -> error("Unsupported StringEmitter: ${emitter::class.java.name}")
                }
                val vaultEntryName = "$vaultInternalName.class"
                if (writtenEntries.add(vaultEntryName)) {
                    jos.putNextEntry(JarEntry(vaultEntryName))
                    jos.write(vaultBytes)
                    jos.closeEntry()
                }
            }
        }
    }

    private fun processEntry(
        entryName: String,
        bytesProvider: () -> ByteArray,
        jos: JarOutputStream,
        writtenEntries: MutableSet<String>,
        targetPackages: List<String>,
        emitter: StringEmitter,
        vaultInternalName: String,
        minLen: Int
    ) {
        if (shouldSkipEntry(entryName) || !writtenEntries.add(entryName)) {
            return
        }
        val raw = bytesProvider()
        val outputBytes = if (entryName.endsWith(".class") && !entryName.startsWith("META-INF/")) {
            val classNameDots = entryName.removeSuffix(".class").replace('/', '.')
            if (classNameDots != vaultInternalName.replace('/', '.') &&
                StringVaultClassVisitor.shouldInstrumentClass(classNameDots, targetPackages)
            ) {
                transformClass(raw, emitter, minLen)
            } else {
                raw
            }
        } else {
            raw
        }
        jos.putNextEntry(JarEntry(entryName))
        jos.write(outputBytes)
        jos.closeEntry()
    }

    internal companion object {
        fun shouldSkipEntry(entryName: String): Boolean {
            if (entryName == "module-info.class" ||
                (entryName.startsWith("META-INF/versions/") && entryName.endsWith("/module-info.class"))
            ) {
                return true
            }
            if (entryName.startsWith("META-INF/") && (
                    entryName.endsWith(".SF") ||
                        entryName.endsWith(".RSA") ||
                        entryName.endsWith(".DSA") ||
                        entryName.endsWith(".EC")
                    )
            ) {
                return true
            }
            return false
        }
    }

    private fun transformClass(
        classBytes: ByteArray,
        emitter: StringEmitter,
        minLen: Int
    ): ByteArray {
        val cr = ClassReader(classBytes)
        val cw = ClassWriter(cr, ClassWriter.COMPUTE_MAXS)
        val visitor = StringVaultClassVisitor(
            cv = cw,
            emitter = emitter,
            minLength = minLen
        )
        cr.accept(visitor, 0)
        return cw.toByteArray()
    }
}
