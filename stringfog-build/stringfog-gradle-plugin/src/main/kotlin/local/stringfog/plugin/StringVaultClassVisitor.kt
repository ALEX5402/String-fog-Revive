package local.stringfog.plugin

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * Strategy for rewriting a single string literal instruction at a bytecode call site.
 */
internal interface StringEmitter {
    fun emit(mv: MethodVisitor, value: String)
    val hasEncryptedStrings: Boolean
}

/**
 * Deduplicates strings into an indexed pool and emits compact `ldc <encodedId>; invokestatic d(int)` calls.
 */
internal class PackedStringEmitter(
    private val idCipher: ChaCha20Codec.IdCipher,
    private val vaultInternalName: String,
    private val decryptMethodName: String
) : StringEmitter {
    private val indexByValue = LinkedHashMap<String, Int>()
    private val ordered = ArrayList<String>()

    override val hasEncryptedStrings: Boolean
        get() = ordered.isNotEmpty()

    override fun emit(mv: MethodVisitor, value: String) {
        val idx = indexByValue.getOrPut(value) {
            ordered.size.also { ordered.add(value) }
        }
        mv.visitLdcInsn(idCipher.encodeId(idx))
        mv.visitMethodInsn(
            Opcodes.INVOKESTATIC,
            vaultInternalName,
            decryptMethodName,
            "(I)Ljava/lang/String;",
            false
        )
    }

    fun snapshot(): List<String> = ordered.toList()
}

/**
 * Encrypts each string literal independently with ChaCha20 + a random 8-byte per-call nonce
 * and emits inline `byte[]` arrays at the call site without any shared string table.
 */
internal class InlineBytecodeEmitter(
    private val keyMaterial: ChaCha20Codec.VaultKeyMaterial,
    private val vaultInternalName: String,
    private val decryptMethodName: String,
    private val random: SecureRandom = SecureRandom()
) : StringEmitter {
    private var count: Int = 0

    override val hasEncryptedStrings: Boolean
        get() = count > 0

    override fun emit(mv: MethodVisitor, value: String) {
        count++
        val nonce = ByteArray(8)
        random.nextBytes(nonce)
        val n1 = ChaCha20Codec.readIntBE(nonce, 0)
        val n2 = ChaCha20Codec.readIntBE(nonce, 4)
        val plain = value.toByteArray(StandardCharsets.UTF_8)
        val cipher = ChaCha20Codec.chacha20Xor(keyMaterial.key, 0, keyMaterial.nonce0, n1, n2, plain)

        emitByteArray(mv, cipher)
        emitByteArray(mv, nonce)
        mv.visitMethodInsn(
            Opcodes.INVOKESTATIC,
            vaultInternalName,
            decryptMethodName,
            "([B[B)Ljava/lang/String;",
            false
        )
    }

    private fun emitByteArray(mv: MethodVisitor, data: ByteArray) {
        VaultClassGenerator.pushInt(mv, data.size)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        for (i in data.indices) {
            mv.visitInsn(Opcodes.DUP)
            VaultClassGenerator.pushInt(mv, i)
            VaultClassGenerator.pushInt(mv, data[i].toInt())
            mv.visitInsn(Opcodes.BASTORE)
        }
    }
}

/**
 * Rewrites eligible string constants in target classes using the configured [StringEmitter].
 */
internal class StringVaultClassVisitor(
    cv: ClassVisitor,
    private val emitter: StringEmitter,
    private val minLength: Int
) : ClassVisitor(Opcodes.ASM9, cv) {

    private data class StaticField(val name: String, var value: String?)

    private var internalClassName: String = ""
    private var ignoreClass: Boolean = false
    private var hasClinit: Boolean = false
    private val staticFinalFields = ArrayList<StaticField>()

    override fun visit(
        version: Int,
        access: Int,
        name: String,
        signature: String?,
        superName: String?,
        interfaces: Array<out String>?
    ) {
        internalClassName = name
        super.visit(version, access, name, signature, superName, interfaces)
    }

    override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? {
        if (isIgnoreAnnotation(descriptor)) {
            ignoreClass = true
        }
        return super.visitAnnotation(descriptor, visible)
    }

    override fun visitField(
        access: Int,
        name: String,
        descriptor: String?,
        signature: String?,
        value: Any?
    ): FieldVisitor? {
        var newValue = value
        if (!ignoreClass && descriptor == STRING_DESC) {
            val isStatic = (access and Opcodes.ACC_STATIC) != 0
            val isFinal = (access and Opcodes.ACC_FINAL) != 0
            if (isStatic && isFinal) {
                val strVal = value as? String
                if (strVal == null || shouldEncrypt(strVal)) {
                    staticFinalFields.add(StaticField(name, strVal))
                    newValue = null
                }
            }
        }
        return super.visitField(access, name, descriptor, signature, newValue)
    }

    override fun visitMethod(
        access: Int,
        name: String,
        descriptor: String?,
        signature: String?,
        exceptions: Array<out String>?
    ): MethodVisitor? {
        val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
        if (mv == null || ignoreClass) {
            return mv
        }

        if (name == "<clinit>") {
            hasClinit = true
            return ClinitMethodVisitor(mv)
        }

        return StandardMethodVisitor(mv)
    }

    override fun visitEnd() {
        if (!ignoreClass && !hasClinit && staticFinalFields.any { it.value != null && shouldEncrypt(it.value!!) }) {
            val mv = super.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null)
            if (mv != null) {
                mv.visitCode()
                for (field in staticFinalFields) {
                    val value = field.value ?: continue
                    if (!shouldEncrypt(value)) continue
                    emitter.emit(mv, value)
                    mv.visitFieldInsn(Opcodes.PUTSTATIC, internalClassName, field.name, STRING_DESC)
                }
                mv.visitInsn(Opcodes.RETURN)
                mv.visitMaxs(1, 0)
                mv.visitEnd()
            }
        }
        super.visitEnd()
    }

    private inner class ClinitMethodVisitor(mv: MethodVisitor) : MethodVisitor(Opcodes.ASM9, mv) {
        private var lastStashedString: String? = null

        override fun visitCode() {
            super.visitCode()
            for (field in staticFinalFields) {
                val value = field.value ?: continue
                if (!shouldEncrypt(value)) continue
                emitter.emit(mv, value)
                super.visitFieldInsn(Opcodes.PUTSTATIC, internalClassName, field.name, STRING_DESC)
            }
        }

        override fun visitLdcInsn(value: Any?) {
            if (value is String && shouldEncrypt(value)) {
                lastStashedString = value
                emitter.emit(mv, value)
            } else {
                lastStashedString = null
                super.visitLdcInsn(value)
            }
        }

        override fun visitFieldInsn(opcode: Int, owner: String?, name: String?, descriptor: String?) {
            val stashed = lastStashedString
            if (stashed != null && opcode == Opcodes.PUTSTATIC && owner == internalClassName && descriptor == STRING_DESC) {
                staticFinalFields.firstOrNull { it.name == name && it.value == null }?.let {
                    it.value = stashed
                }
            }
            lastStashedString = null
            super.visitFieldInsn(opcode, owner, name, descriptor)
        }

        override fun visitInsn(opcode: Int) {
            lastStashedString = null
            super.visitInsn(opcode)
        }

        override fun visitIntInsn(opcode: Int, operand: Int) {
            lastStashedString = null
            super.visitIntInsn(opcode, operand)
        }

        override fun visitVarInsn(opcode: Int, varIndex: Int) {
            lastStashedString = null
            super.visitVarInsn(opcode, varIndex)
        }

        override fun visitTypeInsn(opcode: Int, type: String?) {
            lastStashedString = null
            super.visitTypeInsn(opcode, type)
        }

        override fun visitMethodInsn(opcode: Int, owner: String?, name: String?, descriptor: String?, isInterface: Boolean) {
            lastStashedString = null
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
        }

        override fun visitInvokeDynamicInsn(name: String?, descriptor: String?, bootstrapMethodHandle: Handle?, vararg bootstrapMethodArguments: Any?) {
            lastStashedString = null
            super.visitInvokeDynamicInsn(name, descriptor, bootstrapMethodHandle, *bootstrapMethodArguments)
        }

        override fun visitJumpInsn(opcode: Int, label: Label?) {
            lastStashedString = null
            super.visitJumpInsn(opcode, label)
        }

        override fun visitIincInsn(varIndex: Int, increment: Int) {
            lastStashedString = null
            super.visitIincInsn(varIndex, increment)
        }

        override fun visitTableSwitchInsn(min: Int, max: Int, dflt: Label?, vararg labels: Label?) {
            lastStashedString = null
            super.visitTableSwitchInsn(min, max, dflt, *labels)
        }

        override fun visitLookupSwitchInsn(dflt: Label?, keys: IntArray?, labels: Array<out Label>?) {
            lastStashedString = null
            super.visitLookupSwitchInsn(dflt, keys, labels)
        }

        override fun visitMultiANewArrayInsn(descriptor: String?, numDimensions: Int) {
            lastStashedString = null
            super.visitMultiANewArrayInsn(descriptor, numDimensions)
        }
    }

    private inner class StandardMethodVisitor(mv: MethodVisitor) : MethodVisitor(Opcodes.ASM9, mv) {
        private var ignoreMethod: Boolean = false

        override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? {
            if (isIgnoreAnnotation(descriptor)) {
                ignoreMethod = true
            }
            return super.visitAnnotation(descriptor, visible)
        }

        override fun visitLdcInsn(value: Any?) {
            if (!ignoreMethod && value is String && shouldEncrypt(value)) {
                val matchingStatic = staticFinalFields.firstOrNull { it.value == value }
                if (matchingStatic != null) {
                    super.visitFieldInsn(Opcodes.GETSTATIC, internalClassName, matchingStatic.name, STRING_DESC)
                    return
                }
                emitter.emit(mv, value)
                return
            }
            super.visitLdcInsn(value)
        }
    }

    private fun shouldEncrypt(value: String): Boolean = value.length >= minLength

    companion object {
        private const val STRING_DESC = "Ljava/lang/String;"

        private val IGNORED_SHORT_NAMES = setOf("R", "R2", "BuildConfig", "StringFog")

        fun shouldInstrumentClass(classNameDots: String, packages: List<String>): Boolean {
            if (classNameDots.isBlank()) return false
            val shortName = classNameDots.substringAfterLast('.')
            if (shortName in IGNORED_SHORT_NAMES || shortName.startsWith("R$")) {
                return false
            }
            if (packages.isEmpty()) {
                return true
            }
            return packages.any { pkg -> classNameDots.startsWith("$pkg.") }
        }

        private fun isIgnoreAnnotation(descriptor: String?): Boolean {
            if (descriptor == null) return false
            return descriptor.endsWith("/FogIgnore;") || descriptor.endsWith("/StringFogIgnore;")
        }
    }
}
