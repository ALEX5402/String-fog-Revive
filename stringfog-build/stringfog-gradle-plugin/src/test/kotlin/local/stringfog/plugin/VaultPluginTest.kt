package local.stringfog.plugin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.util.CheckClassAdapter
import java.io.PrintWriter
import java.io.StringWriter
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class VaultPluginTest {

    @Test
    fun chacha20MatchesRfc8439TestVector() {
        val keyBytes = ByteArray(32) { it.toByte() }
        val key = IntArray(8) { i -> readIntLE(keyBytes, i * 4) }
        val nonceBytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x4a,
            0x00, 0x00, 0x00, 0x00
        )
        val n0 = readIntLE(nonceBytes, 0)
        val n1 = readIntLE(nonceBytes, 4)
        val n2 = readIntLE(nonceBytes, 8)
        val plaintext = ("Ladies and Gentlemen of the class of '99: " +
            "If I could offer you only one tip for the future, sunscreen would be it.")
            .toByteArray(Charsets.US_ASCII)

        val expectedHex =
            "6e2e359a2568f98041ba0728dd0d6981" +
            "e97e7aec1d4360c20a27afccfd9fae0b" +
            "f91b65c5524733ab8f593dabcd62b357" +
            "1639d624e65152ab8f530c359f0861d8" +
            "07ca0dbf500d6a6156a38e088a22b65e" +
            "52bc514d16ccf806818ce91ab7793736" +
            "5af90bbf74a35be6b40b8eedf2785e42" +
            "874d"

        val actual = ChaCha20Codec.chacha20Xor(key, 1, n0, n1, n2, plaintext)
        assertArrayEquals(hexToBytes(expectedHex), actual)
        assertArrayEquals(plaintext, ChaCha20Codec.chacha20Xor(key, 1, n0, n1, n2, actual))
    }

    @Test
    fun generatedVaultBytecodeDecryptsCachesAndHandlesMultiChunkPayloads() {
        val strings = mutableListOf(
            "a",
            "ab",
            "abc",
            "https://api.example.com/v1/",
            "demo-secret-api-key-98765",
            "Hello 世界 🚀",
            "X".repeat(250)
        )
        for (i in 0 until 200) {
            strings.add("entry-$i-" + "0123456789abcdef".repeat(12))
        }

        val rng = SecureRandom()
        val idCipher = ChaCha20Codec.IdCipher(rng)
        val spec = ChaCha20Codec.buildVaultSpec(strings, rng, idCipher)
        assertTrue("Expected multi-chunk blob", spec.chunks.size > 1)

        val vaultInternal = "com/example/comicontrol/TestVault"
        val vaultBytes = VaultClassGenerator.generate(vaultInternal, "a1b", spec)

        val loader = InMemoryClassLoader(
            mapOf("com.example.comicontrol.TestVault" to vaultBytes)
        )
        val vaultClass = loader.loadClass("com.example.comicontrol.TestVault")
        val decrypt = vaultClass.getMethod("a1b", Int::class.javaPrimitiveType)

        for (i in strings.indices) {
            val encodedId = spec.encodeId(i)
            val first = decrypt.invoke(null, encodedId) as String
            val second = decrypt.invoke(null, encodedId) as String
            assertEquals("Mismatch at index $i", strings[i], first)
            assertSame("Expected cached instance at index $i", first, second)
        }

        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 50).map { i ->
                Callable { decrypt.invoke(null, spec.encodeId(i)) as String }
            }
            val results = pool.invokeAll(tasks).map { it.get() }
            assertEquals(strings.take(50), results)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun packedModeRewritesStringsAndHonorsFogIgnore() {
        val rng = SecureRandom()
        val idCipher = ChaCha20Codec.IdCipher(rng)
        val keyMaterial = ChaCha20Codec.generateKeyMaterial(rng)
        val vaultInternal = "com/example/comicontrol/SvPacked"
        val emitter = PackedStringEmitter(idCipher, vaultInternal, "d0")

        verifySampleTransformation(
            emitter = emitter,
            vaultDotName = "com.example.comicontrol.SvPacked",
            vaultBytesProvider = {
                val spec = ChaCha20Codec.buildVaultSpec(emitter.snapshot(), rng, idCipher, keyMaterial)
                VaultClassGenerator.generate(vaultInternal, "d0", spec)
            }
        )
    }

    @Test
    fun bytecodeModeRewritesStringsInlineAndHandlesLongUnicodePayloads() {
        val rng = SecureRandom()
        val keyMaterial = ChaCha20Codec.generateKeyMaterial(rng)
        val vaultInternal = "com/example/comicontrol/SvInline"
        val emitter = InlineBytecodeEmitter(keyMaterial, vaultInternal, "b1c", rng)

        verifySampleTransformation(
            emitter = emitter,
            vaultDotName = "com.example.comicontrol.SvInline",
            vaultBytesProvider = {
                VaultClassGenerator.generateInline(vaultInternal, "b1c", keyMaterial)
            }
        )
    }

    private fun verifySampleTransformation(
        emitter: StringEmitter,
        vaultDotName: String,
        vaultBytesProvider: () -> ByteArray
    ) {
        val longUnicode = "Hello 世界 🚀 " + "Z".repeat(140)
        val sampleInternal = "com/example/comicontrol/SampleTarget"
        val cwRaw = ClassWriter(ClassWriter.COMPUTE_MAXS)
        cwRaw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL, sampleInternal, null, "java/lang/Object", null)
        cwRaw.visitField(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
            "CONST_TOKEN",
            "Ljava/lang/String;",
            null,
            "const-secret-value"
        ).visitEnd()

        cwRaw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(1, 1)
            visitEnd()
        }
        cwRaw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getInline", "()Ljava/lang/String;", null, null).apply {
            visitCode()
            visitLdcInsn("inline-secret-value")
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        cwRaw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getLongUnicode", "()Ljava/lang/String;", null, null).apply {
            visitCode()
            visitLdcInsn(longUnicode)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        cwRaw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getConstViaLdc", "()Ljava/lang/String;", null, null).apply {
            visitCode()
            visitLdcInsn("const-secret-value")
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        cwRaw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "getIgnored", "()Ljava/lang/String;", null, null).apply {
            visitAnnotation("Lcom/example/comicontrol/FogIgnore;", false).visitEnd()
            visitCode()
            visitLdcInsn("visible-ignored-value")
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        cwRaw.visitEnd()

        val cr = ClassReader(cwRaw.toByteArray())
        val cwTransformed = ClassWriter(cr, ClassWriter.COMPUTE_MAXS)
        val visitor = StringVaultClassVisitor(cwTransformed, emitter, 1)
        cr.accept(visitor, 0)
        val transformedBytes = cwTransformed.toByteArray()
        val vaultBytes = vaultBytesProvider()

        verifyClassBytecode(transformedBytes)
        verifyClassBytecode(vaultBytes)

        assertTrue(emitter.hasEncryptedStrings)
        val seenLdcs = collectMethodLdcs(transformedBytes)
        assertFalse(seenLdcs["getInline"].orEmpty().contains("inline-secret-value"))
        assertFalse(seenLdcs["getLongUnicode"].orEmpty().contains(longUnicode))
        assertFalse(seenLdcs["getConstViaLdc"].orEmpty().contains("const-secret-value"))
        assertTrue(seenLdcs["getIgnored"].orEmpty().contains("visible-ignored-value"))

        val loader = InMemoryClassLoader(
            mapOf(
                "com.example.comicontrol.SampleTarget" to transformedBytes,
                vaultDotName to vaultBytes
            )
        )
        val targetCls = loader.loadClass("com.example.comicontrol.SampleTarget")
        assertEquals("const-secret-value", targetCls.getField("CONST_TOKEN").get(null))
        assertEquals("inline-secret-value", targetCls.getMethod("getInline").invoke(null))
        assertEquals(longUnicode, targetCls.getMethod("getLongUnicode").invoke(null))
        assertEquals("const-secret-value", targetCls.getMethod("getConstViaLdc").invoke(null))
        assertEquals("visible-ignored-value", targetCls.getMethod("getIgnored").invoke(null))
    }

    @Test
    fun jarFilterSkipsSignaturesAndModuleInfo() {
        assertTrue(StringVaultTask.shouldSkipEntry("module-info.class"))
        assertTrue(StringVaultTask.shouldSkipEntry("META-INF/versions/9/module-info.class"))
        assertTrue(StringVaultTask.shouldSkipEntry("META-INF/CERT.RSA"))
        assertTrue(StringVaultTask.shouldSkipEntry("META-INF/MANIFEST.SF"))
        assertFalse(StringVaultTask.shouldSkipEntry("com/example/comicontrol/MainActivity.class"))
        assertFalse(StringVaultTask.shouldSkipEntry("META-INF/services/com.example.Service"))
    }

    private fun verifyClassBytecode(classBytes: ByteArray) {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        CheckClassAdapter.verify(ClassReader(classBytes), VaultPluginTest::class.java.classLoader, false, pw)
        val out = sw.toString()
        assertTrue("Bytecode verification failed:\n$out", out.isEmpty())
    }

    private fun collectMethodLdcs(classBytes: ByteArray): Map<String, List<Any>> {
        val result = HashMap<String, MutableList<Any>>()
        ClassReader(classBytes).accept(object : ClassVisitor(Opcodes.ASM9) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor {
                val list = result.getOrPut(name) { ArrayList() }
                return object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitLdcInsn(value: Any?) {
                        if (value != null) list.add(value)
                    }
                }
            }
        }, 0)
        return result
    }

    private class InMemoryClassLoader(private val classes: Map<String, ByteArray>) :
        ClassLoader(VaultPluginTest::class.java.classLoader) {
        override fun findClass(name: String): Class<*> {
            val bytes = classes[name] ?: return super.findClass(name)
            return defineClass(name, bytes, 0, bytes.size)
        }
    }

    private fun readIntLE(buf: ByteArray, offset: Int): Int {
        return (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun hexToBytes(hex: String): ByteArray {
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
