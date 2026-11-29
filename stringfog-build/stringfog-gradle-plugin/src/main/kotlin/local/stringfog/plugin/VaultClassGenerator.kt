package local.stringfog.plugin

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * Generates standalone JVM/Android-compatible Vault classes for both [EncryptionMode.PACKED]
 * and [EncryptionMode.BYTECODE] modes with shared ChaCha20 and key-reconstruction emitters.
 */
internal object VaultClassGenerator {
    private const val FIELD_BLOB = "b"
    private const val FIELD_KEY = "k"
    private const val FIELD_OFFSETS = "o"
    private const val FIELD_LENGTHS = "l"
    private const val FIELD_CACHE = "c"

    private const val METHOD_UNPACK = "u"
    private const val METHOD_CHACHA = "x"
    private const val METHOD_QROUND = "q"

    private const val ATOMIC_ARRAY_INTERNAL = "java/util/concurrent/atomic/AtomicReferenceArray"
    private const val ATOMIC_ARRAY_DESC = "L$ATOMIC_ARRAY_INTERNAL;"

    fun generate(
        vaultInternalName: String,
        decryptMethodName: String,
        spec: ChaCha20Codec.VaultSpec
    ): ByteArray {
        val cw = createClassHeader(vaultInternalName)
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD_BLOB, "[B", null, null).visitEnd()
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD_KEY, "[I", null, null).visitEnd()
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD_OFFSETS, "[I", null, null).visitEnd()
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD_LENGTHS, "[I", null, null).visitEnd()
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD_CACHE, ATOMIC_ARRAY_DESC, null, null).visitEnd()

        emitPrivateInit(cw)
        emitPackedClinit(cw, vaultInternalName, spec)
        emitUnpack(cw, spec.alphabet)
        emitChacha(cw, vaultInternalName, spec.keyMaterial)
        emitQuarterRound(cw)
        emitPackedDecrypt(cw, vaultInternalName, decryptMethodName, spec)

        cw.visitEnd()
        return cw.toByteArray()
    }

    fun generateInline(
        vaultInternalName: String,
        decryptMethodName: String,
        keyMaterial: ChaCha20Codec.VaultKeyMaterial
    ): ByteArray {
        val cw = createClassHeader(vaultInternalName)
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL, FIELD_KEY, "[I", null, null).visitEnd()

        emitPrivateInit(cw)
        val clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null)
        clinit.visitCode()
        emitReconstructKey(clinit, vaultInternalName, keyMaterial)
        clinit.visitInsn(Opcodes.POP)
        clinit.visitInsn(Opcodes.RETURN)
        clinit.visitMaxs(0, 0)
        clinit.visitEnd()

        emitChacha(cw, vaultInternalName, keyMaterial)
        emitQuarterRound(cw)
        emitInlineDecrypt(cw, vaultInternalName, decryptMethodName, keyMaterial.nonce0)

        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun createClassHeader(vaultInternalName: String): ClassWriter {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(
            Opcodes.V11,
            Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
            vaultInternalName,
            null,
            "java/lang/Object",
            null
        )
        return cw
    }

    private fun emitPrivateInit(cw: ClassWriter) {
        val mv = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>", "()V", null, null)
        mv.visitCode()
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    /** Leaves reconstructed key int[] on top of the operand stack and stores it in [FIELD_KEY]. */
    private fun emitReconstructKey(
        mv: MethodVisitor,
        owner: String,
        km: ChaCha20Codec.VaultKeyMaterial
    ) {
        pushInt(mv, 8)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT)
        for (i in 0 until 8) {
            mv.visitInsn(Opcodes.DUP)
            pushInt(mv, i)
            pushInt(mv, km.keyA[i])
            pushInt(mv, km.keyB[i])
            pushInt(mv, km.keyRot[i])
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "rotateLeft", "(II)I", false)
            mv.visitInsn(Opcodes.IXOR)
            mv.visitInsn(Opcodes.IASTORE)
        }
        mv.visitInsn(Opcodes.DUP)
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, FIELD_KEY, "[I")
    }

    private fun emitPackedClinit(
        cw: ClassWriter,
        owner: String,
        spec: ChaCha20Codec.VaultSpec
    ) {
        val mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null)
        mv.visitCode()

        emitReconstructKey(mv, owner, spec.keyMaterial)
        mv.visitVarInsn(Opcodes.ASTORE, 0) // local 0: int[] key

        // 1: byte[] blob = u(new String[] { ... })
        pushInt(mv, spec.chunks.size)
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/String")
        for (i in spec.chunks.indices) {
            mv.visitInsn(Opcodes.DUP)
            pushInt(mv, i)
            mv.visitLdcInsn(spec.chunks[i])
            mv.visitInsn(Opcodes.AASTORE)
        }
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, METHOD_UNPACK, "([Ljava/lang/String;)[B", false)
        mv.visitInsn(Opcodes.DUP)
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, FIELD_BLOB, "[B")
        mv.visitVarInsn(Opcodes.ASTORE, 1) // local 1: byte[] blob

        // 2: Decrypt first 4 bytes to read entry count
        pushInt(mv, 4)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        mv.visitVarInsn(Opcodes.ASTORE, 2) // local 2: byte[] hdr4

        mv.visitVarInsn(Opcodes.ALOAD, 0)
        pushInt(mv, spec.keyMaterial.nonce0)
        pushInt(mv, spec.nonce1)
        pushInt(mv, spec.headerSalt)
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ALOAD, 2)
        pushInt(mv, 4)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, METHOD_CHACHA, "([IIII[BI[BI)V", false)

        emitReadIntBE(mv, 2, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 3) // local 3: int count

        // 3: Decrypt full header (4 + count * 4 bytes)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        pushInt(mv, 4)
        mv.visitInsn(Opcodes.IMUL)
        pushInt(mv, 4)
        mv.visitInsn(Opcodes.IADD)
        mv.visitInsn(Opcodes.DUP)
        mv.visitVarInsn(Opcodes.ISTORE, 4) // local 4: int hdrBytes
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        mv.visitVarInsn(Opcodes.ASTORE, 5) // local 5: byte[] hdr

        mv.visitVarInsn(Opcodes.ALOAD, 0)
        pushInt(mv, spec.keyMaterial.nonce0)
        pushInt(mv, spec.nonce1)
        pushInt(mv, spec.headerSalt)
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ALOAD, 5)
        mv.visitVarInsn(Opcodes.ILOAD, 4)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, METHOD_CHACHA, "([IIII[BI[BI)V", false)

        // 4: Populate OFFSETS, LENGTHS, and CACHE
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT)
        mv.visitInsn(Opcodes.DUP)
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, FIELD_OFFSETS, "[I")
        mv.visitVarInsn(Opcodes.ASTORE, 6) // local 6: int[] offs

        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT)
        mv.visitInsn(Opcodes.DUP)
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, FIELD_LENGTHS, "[I")
        mv.visitVarInsn(Opcodes.ASTORE, 7) // local 7: int[] lens

        mv.visitVarInsn(Opcodes.ILOAD, 4)
        mv.visitVarInsn(Opcodes.ISTORE, 8) // local 8: int pos = hdrBytes
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 9) // local 9: int i = 0

        val loopStart = Label()
        val loopEnd = Label()
        mv.visitLabel(loopStart)
        mv.visitVarInsn(Opcodes.ILOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, loopEnd)

        mv.visitVarInsn(Opcodes.ILOAD, 9)
        pushInt(mv, 2)
        mv.visitInsn(Opcodes.ISHL)
        pushInt(mv, 4)
        mv.visitInsn(Opcodes.IADD)
        mv.visitVarInsn(Opcodes.ISTORE, 10) // local 10: byteOffset

        emitReadIntBEAtLocalOffset(mv, 5, 10)
        mv.visitVarInsn(Opcodes.ISTORE, 11) // local 11: len

        mv.visitVarInsn(Opcodes.ALOAD, 7)
        mv.visitVarInsn(Opcodes.ILOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitInsn(Opcodes.IASTORE)

        mv.visitVarInsn(Opcodes.ALOAD, 6)
        mv.visitVarInsn(Opcodes.ILOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 8)
        mv.visitInsn(Opcodes.IASTORE)

        mv.visitVarInsn(Opcodes.ILOAD, 8)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitInsn(Opcodes.IADD)
        mv.visitVarInsn(Opcodes.ISTORE, 8)

        mv.visitIincInsn(9, 1)
        mv.visitJumpInsn(Opcodes.GOTO, loopStart)
        mv.visitLabel(loopEnd)

        mv.visitTypeInsn(Opcodes.NEW, ATOMIC_ARRAY_INTERNAL)
        mv.visitInsn(Opcodes.DUP)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, ATOMIC_ARRAY_INTERNAL, "<init>", "(I)V", false)
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, FIELD_CACHE, ATOMIC_ARRAY_DESC)

        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun emitUnpack(cw: ClassWriter, alphabet: String) {
        val mv = cw.visitMethod(
            Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC,
            METHOD_UNPACK,
            "([Ljava/lang/String;)[B",
            null,
            null
        )
        mv.visitCode()
        pushInt(mv, 128)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        mv.visitVarInsn(Opcodes.ASTORE, 1)

        mv.visitLdcInsn(alphabet)
        mv.visitVarInsn(Opcodes.ASTORE, 2)

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 3)
        val alphaStart = Label()
        val alphaEnd = Label()
        mv.visitLabel(alphaStart)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        pushInt(mv, 64)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, alphaEnd)
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitVarInsn(Opcodes.ALOAD, 2)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitInsn(Opcodes.I2B)
        mv.visitInsn(Opcodes.BASTORE)
        mv.visitIincInsn(3, 1)
        mv.visitJumpInsn(Opcodes.GOTO, alphaStart)
        mv.visitLabel(alphaEnd)

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 4)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 3)
        val lenLoop = Label()
        val lenEnd = Label()
        mv.visitLabel(lenLoop)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitInsn(Opcodes.ARRAYLENGTH)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, lenEnd)
        mv.visitVarInsn(Opcodes.ILOAD, 4)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitInsn(Opcodes.AALOAD)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false)
        mv.visitInsn(Opcodes.IADD)
        mv.visitVarInsn(Opcodes.ISTORE, 4)
        mv.visitIincInsn(3, 1)
        mv.visitJumpInsn(Opcodes.GOTO, lenLoop)
        mv.visitLabel(lenEnd)

        mv.visitVarInsn(Opcodes.ILOAD, 4)
        pushInt(mv, 6)
        mv.visitInsn(Opcodes.IMUL)
        pushInt(mv, 3)
        mv.visitInsn(Opcodes.IUSHR)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        mv.visitVarInsn(Opcodes.ASTORE, 5)

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 6)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 7)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 8)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 3)

        val chunkLoop = Label()
        val chunkEnd = Label()
        mv.visitLabel(chunkLoop)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitInsn(Opcodes.ARRAYLENGTH)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, chunkEnd)

        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, 3)
        mv.visitInsn(Opcodes.AALOAD)
        mv.visitVarInsn(Opcodes.ASTORE, 9)
        mv.visitVarInsn(Opcodes.ALOAD, 9)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false)
        mv.visitVarInsn(Opcodes.ISTORE, 10)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 11)

        val charLoop = Label()
        val charEnd = Label()
        mv.visitLabel(charLoop)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitVarInsn(Opcodes.ILOAD, 10)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, charEnd)

        mv.visitVarInsn(Opcodes.ILOAD, 7)
        pushInt(mv, 6)
        mv.visitInsn(Opcodes.ISHL)
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitVarInsn(Opcodes.ALOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false)
        mv.visitInsn(Opcodes.BALOAD)
        pushInt(mv, 0x3F)
        mv.visitInsn(Opcodes.IAND)
        mv.visitInsn(Opcodes.IOR)
        mv.visitVarInsn(Opcodes.ISTORE, 7)
        mv.visitIincInsn(8, 6)

        val skipEmit = Label()
        mv.visitVarInsn(Opcodes.ILOAD, 8)
        pushInt(mv, 8)
        mv.visitJumpInsn(Opcodes.IF_ICMPLT, skipEmit)
        mv.visitIincInsn(8, -8)
        mv.visitVarInsn(Opcodes.ALOAD, 5)
        mv.visitVarInsn(Opcodes.ILOAD, 6)
        mv.visitIincInsn(6, 1)
        mv.visitVarInsn(Opcodes.ILOAD, 7)
        mv.visitVarInsn(Opcodes.ILOAD, 8)
        mv.visitInsn(Opcodes.IUSHR)
        mv.visitInsn(Opcodes.I2B)
        mv.visitInsn(Opcodes.BASTORE)
        mv.visitLabel(skipEmit)

        mv.visitIincInsn(11, 1)
        mv.visitJumpInsn(Opcodes.GOTO, charLoop)
        mv.visitLabel(charEnd)

        mv.visitIincInsn(3, 1)
        mv.visitJumpInsn(Opcodes.GOTO, chunkLoop)
        mv.visitLabel(chunkEnd)

        mv.visitVarInsn(Opcodes.ALOAD, 5)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun emitChacha(
        cw: ClassWriter,
        owner: String,
        km: ChaCha20Codec.VaultKeyMaterial
    ) {
        // void x(int[] key, int n0, int n1, int n2, byte[] src, int srcOff, byte[] dst, int len)
        val mv = cw.visitMethod(
            Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC,
            METHOD_CHACHA,
            "([IIII[BI[BI)V",
            null,
            null
        )
        mv.visitCode()
        pushInt(mv, 16)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT)
        mv.visitVarInsn(Opcodes.ASTORE, 8)

        pushInt(mv, 16)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT)
        mv.visitVarInsn(Opcodes.ASTORE, 9)

        for (i in 0 until 4) {
            mv.visitVarInsn(Opcodes.ALOAD, 8)
            pushInt(mv, i)
            pushInt(mv, km.chachaMasked[i])
            pushInt(mv, km.chachaMask[i])
            mv.visitInsn(Opcodes.IXOR)
            mv.visitInsn(Opcodes.IASTORE)
        }
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ALOAD, 8)
        pushInt(mv, 4)
        pushInt(mv, 8)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V", false)

        for ((idx, paramLocal) in listOf(13 to 1, 14 to 2, 15 to 3)) {
            mv.visitVarInsn(Opcodes.ALOAD, 8)
            pushInt(mv, idx)
            mv.visitVarInsn(Opcodes.ILOAD, paramLocal)
            mv.visitInsn(Opcodes.IASTORE)
        }

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 10)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 11)

        val outerStart = Label()
        val outerEnd = Label()
        mv.visitLabel(outerStart)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitVarInsn(Opcodes.ILOAD, 7)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, outerEnd)

        mv.visitVarInsn(Opcodes.ALOAD, 8)
        pushInt(mv, 12)
        mv.visitVarInsn(Opcodes.ILOAD, 10)
        mv.visitIincInsn(10, 1)
        mv.visitInsn(Opcodes.IASTORE)

        mv.visitVarInsn(Opcodes.ALOAD, 8)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ALOAD, 9)
        pushInt(mv, 0)
        pushInt(mv, 16)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V", false)

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 12)
        val roundStart = Label()
        val roundEnd = Label()
        mv.visitLabel(roundStart)
        mv.visitVarInsn(Opcodes.ILOAD, 12)
        pushInt(mv, 10)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, roundEnd)

        val rounds = arrayOf(
            intArrayOf(0, 4, 8, 12),
            intArrayOf(1, 5, 9, 13),
            intArrayOf(2, 6, 10, 14),
            intArrayOf(3, 7, 11, 15),
            intArrayOf(0, 5, 10, 15),
            intArrayOf(1, 6, 11, 12),
            intArrayOf(2, 7, 8, 13),
            intArrayOf(3, 4, 9, 14)
        )
        for (qr in rounds) {
            mv.visitVarInsn(Opcodes.ALOAD, 9)
            pushInt(mv, qr[0])
            pushInt(mv, qr[1])
            pushInt(mv, qr[2])
            pushInt(mv, qr[3])
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, METHOD_QROUND, "([IIIII)V", false)
        }

        mv.visitIincInsn(12, 1)
        mv.visitJumpInsn(Opcodes.GOTO, roundStart)
        mv.visitLabel(roundEnd)

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 12)
        val addStart = Label()
        val addEnd = Label()
        mv.visitLabel(addStart)
        mv.visitVarInsn(Opcodes.ILOAD, 12)
        pushInt(mv, 16)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, addEnd)
        mv.visitVarInsn(Opcodes.ALOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 12)
        mv.visitVarInsn(Opcodes.ALOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 12)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitVarInsn(Opcodes.ALOAD, 8)
        mv.visitVarInsn(Opcodes.ILOAD, 12)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitInsn(Opcodes.IADD)
        mv.visitInsn(Opcodes.IASTORE)
        mv.visitIincInsn(12, 1)
        mv.visitJumpInsn(Opcodes.GOTO, addStart)
        mv.visitLabel(addEnd)

        pushInt(mv, 64)
        mv.visitVarInsn(Opcodes.ILOAD, 7)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitInsn(Opcodes.ISUB)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "min", "(II)I", false)
        mv.visitVarInsn(Opcodes.ISTORE, 13)

        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ISTORE, 14)
        val xorStart = Label()
        val xorEnd = Label()
        mv.visitLabel(xorStart)
        mv.visitVarInsn(Opcodes.ILOAD, 14)
        mv.visitVarInsn(Opcodes.ILOAD, 13)
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, xorEnd)

        mv.visitVarInsn(Opcodes.ALOAD, 6)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitVarInsn(Opcodes.ILOAD, 14)
        mv.visitInsn(Opcodes.IADD)

        mv.visitVarInsn(Opcodes.ALOAD, 4)
        mv.visitVarInsn(Opcodes.ILOAD, 5)
        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitInsn(Opcodes.IADD)
        mv.visitVarInsn(Opcodes.ILOAD, 14)
        mv.visitInsn(Opcodes.IADD)
        mv.visitInsn(Opcodes.BALOAD)

        mv.visitVarInsn(Opcodes.ALOAD, 9)
        mv.visitVarInsn(Opcodes.ILOAD, 14)
        pushInt(mv, 2)
        mv.visitInsn(Opcodes.IUSHR)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitVarInsn(Opcodes.ILOAD, 14)
        pushInt(mv, 3)
        mv.visitInsn(Opcodes.IAND)
        pushInt(mv, 3)
        mv.visitInsn(Opcodes.ISHL)
        mv.visitInsn(Opcodes.IUSHR)

        mv.visitInsn(Opcodes.IXOR)
        mv.visitInsn(Opcodes.I2B)
        mv.visitInsn(Opcodes.BASTORE)

        mv.visitIincInsn(14, 1)
        mv.visitJumpInsn(Opcodes.GOTO, xorStart)
        mv.visitLabel(xorEnd)

        mv.visitVarInsn(Opcodes.ILOAD, 11)
        mv.visitVarInsn(Opcodes.ILOAD, 13)
        mv.visitInsn(Opcodes.IADD)
        mv.visitVarInsn(Opcodes.ISTORE, 11)
        mv.visitJumpInsn(Opcodes.GOTO, outerStart)
        mv.visitLabel(outerEnd)

        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun emitQuarterRound(cw: ClassWriter) {
        val mv = cw.visitMethod(
            Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC,
            METHOD_QROUND,
            "([IIIII)V",
            null,
            null
        )
        mv.visitCode()
        emitAddXorRotate(mv, 1, 2, 4, 16)
        emitAddXorRotate(mv, 3, 4, 2, 12)
        emitAddXorRotate(mv, 1, 2, 4, 8)
        emitAddXorRotate(mv, 3, 4, 2, 7)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun emitAddXorRotate(
        mv: MethodVisitor,
        targetLocal: Int,
        addLocal: Int,
        rotTargetLocal: Int,
        rotBits: Int
    ) {
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, targetLocal)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, targetLocal)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, addLocal)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitInsn(Opcodes.IADD)
        mv.visitInsn(Opcodes.IASTORE)

        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, rotTargetLocal)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, rotTargetLocal)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitVarInsn(Opcodes.ILOAD, targetLocal)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitInsn(Opcodes.IXOR)
        pushInt(mv, rotBits)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "rotateLeft", "(II)I", false)
        mv.visitInsn(Opcodes.IASTORE)
    }

    private fun emitPackedDecrypt(
        cw: ClassWriter,
        owner: String,
        decryptMethodName: String,
        spec: ChaCha20Codec.VaultSpec
    ) {
        val mv = cw.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            decryptMethodName,
            "(I)Ljava/lang/String;",
            null,
            null
        )
        mv.visitCode()
        mv.visitVarInsn(Opcodes.ILOAD, 0)
        pushInt(mv, spec.idSalt2)
        mv.visitInsn(Opcodes.IXOR)
        pushInt(mv, spec.idMultInv)
        mv.visitInsn(Opcodes.IMUL)
        pushInt(mv, spec.idSalt1)
        mv.visitInsn(Opcodes.IXOR)
        mv.visitVarInsn(Opcodes.ISTORE, 1)

        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_CACHE, ATOMIC_ARRAY_DESC)
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ATOMIC_ARRAY_INTERNAL, "get", "(I)Ljava/lang/Object;", false)
        mv.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/String")
        mv.visitInsn(Opcodes.DUP)
        val cacheMiss = Label()
        mv.visitJumpInsn(Opcodes.IFNULL, cacheMiss)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitLabel(cacheMiss)
        mv.visitInsn(Opcodes.POP)

        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_LENGTHS, "[I")
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitVarInsn(Opcodes.ISTORE, 2)

        mv.visitVarInsn(Opcodes.ILOAD, 2)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        mv.visitVarInsn(Opcodes.ASTORE, 3)

        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_KEY, "[I")
        pushInt(mv, spec.keyMaterial.nonce0)
        pushInt(mv, spec.nonce1)
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        pushInt(mv, spec.entrySalt)
        mv.visitInsn(Opcodes.IXOR)
        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_BLOB, "[B")
        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_OFFSETS, "[I")
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        mv.visitInsn(Opcodes.IALOAD)
        mv.visitVarInsn(Opcodes.ALOAD, 3)
        mv.visitVarInsn(Opcodes.ILOAD, 2)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, METHOD_CHACHA, "([IIII[BI[BI)V", false)

        mv.visitTypeInsn(Opcodes.NEW, "java/lang/String")
        mv.visitInsn(Opcodes.DUP)
        mv.visitVarInsn(Opcodes.ALOAD, 3)
        mv.visitFieldInsn(Opcodes.GETSTATIC, "java/nio/charset/StandardCharsets", "UTF_8", "Ljava/nio/charset/Charset;")
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/String", "<init>", "([BLjava/nio/charset/Charset;)V", false)
        mv.visitVarInsn(Opcodes.ASTORE, 4)

        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_CACHE, ATOMIC_ARRAY_DESC)
        mv.visitVarInsn(Opcodes.ILOAD, 1)
        mv.visitInsn(Opcodes.ACONST_NULL)
        mv.visitVarInsn(Opcodes.ALOAD, 4)
        mv.visitMethodInsn(
            Opcodes.INVOKEVIRTUAL,
            ATOMIC_ARRAY_INTERNAL,
            "compareAndSet",
            "(ILjava/lang/Object;Ljava/lang/Object;)Z",
            false
        )
        mv.visitInsn(Opcodes.POP)

        mv.visitVarInsn(Opcodes.ALOAD, 4)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun emitInlineDecrypt(
        cw: ClassWriter,
        owner: String,
        decryptMethodName: String,
        nonce0: Int
    ) {
        // public static String <decryptMethodName>(byte[] cipher, byte[] nonce)
        val mv = cw.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
            decryptMethodName,
            "([B[B)Ljava/lang/String;",
            null,
            null
        )
        mv.visitCode()
        // local 0: cipher, local 1: nonce
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitInsn(Opcodes.ARRAYLENGTH)
        mv.visitVarInsn(Opcodes.ISTORE, 2) // local 2: len

        mv.visitVarInsn(Opcodes.ILOAD, 2)
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE)
        mv.visitVarInsn(Opcodes.ASTORE, 3) // local 3: byte[] out

        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, FIELD_KEY, "[I")
        pushInt(mv, nonce0)
        emitReadIntBE(mv, 1, 0)
        emitReadIntBE(mv, 1, 4)
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        pushInt(mv, 0)
        mv.visitVarInsn(Opcodes.ALOAD, 3)
        mv.visitVarInsn(Opcodes.ILOAD, 2)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, METHOD_CHACHA, "([IIII[BI[BI)V", false)

        mv.visitTypeInsn(Opcodes.NEW, "java/lang/String")
        mv.visitInsn(Opcodes.DUP)
        mv.visitVarInsn(Opcodes.ALOAD, 3)
        mv.visitFieldInsn(Opcodes.GETSTATIC, "java/nio/charset/StandardCharsets", "UTF_8", "Ljava/nio/charset/Charset;")
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/String", "<init>", "([BLjava/nio/charset/Charset;)V", false)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
    }

    private fun emitReadIntBE(mv: MethodVisitor, arrayLocal: Int, byteOffset: Int) {
        for (shiftIndex in 0 until 4) {
            mv.visitVarInsn(Opcodes.ALOAD, arrayLocal)
            pushInt(mv, byteOffset + shiftIndex)
            mv.visitInsn(Opcodes.BALOAD)
            pushInt(mv, 0xFF)
            mv.visitInsn(Opcodes.IAND)
            val shift = (3 - shiftIndex) * 8
            if (shift > 0) {
                pushInt(mv, shift)
                mv.visitInsn(Opcodes.ISHL)
            }
            if (shiftIndex > 0) {
                mv.visitInsn(Opcodes.IOR)
            }
        }
    }

    private fun emitReadIntBEAtLocalOffset(mv: MethodVisitor, arrayLocal: Int, offsetLocal: Int) {
        for (shiftIndex in 0 until 4) {
            mv.visitVarInsn(Opcodes.ALOAD, arrayLocal)
            mv.visitVarInsn(Opcodes.ILOAD, offsetLocal)
            if (shiftIndex > 0) {
                pushInt(mv, shiftIndex)
                mv.visitInsn(Opcodes.IADD)
            }
            mv.visitInsn(Opcodes.BALOAD)
            pushInt(mv, 0xFF)
            mv.visitInsn(Opcodes.IAND)
            val shift = (3 - shiftIndex) * 8
            if (shift > 0) {
                pushInt(mv, shift)
                mv.visitInsn(Opcodes.ISHL)
            }
            if (shiftIndex > 0) {
                mv.visitInsn(Opcodes.IOR)
            }
        }
    }

    internal fun pushInt(mv: MethodVisitor, value: Int) {
        when (value) {
            -1 -> mv.visitInsn(Opcodes.ICONST_M1)
            0 -> mv.visitInsn(Opcodes.ICONST_0)
            1 -> mv.visitInsn(Opcodes.ICONST_1)
            2 -> mv.visitInsn(Opcodes.ICONST_2)
            3 -> mv.visitInsn(Opcodes.ICONST_3)
            4 -> mv.visitInsn(Opcodes.ICONST_4)
            5 -> mv.visitInsn(Opcodes.ICONST_5)
            in Byte.MIN_VALUE..Byte.MAX_VALUE -> mv.visitIntInsn(Opcodes.BIPUSH, value)
            in Short.MIN_VALUE..Short.MAX_VALUE -> mv.visitIntInsn(Opcodes.SIPUSH, value)
            else -> mv.visitLdcInsn(value)
        }
    }
}
