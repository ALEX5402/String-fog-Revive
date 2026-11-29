package local.stringfog.plugin

import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

/**
 * Selects how encrypted string constants are stored and decrypted at runtime.
 */
enum class EncryptionMode {
    /** Packs all strings into one ChaCha20-encrypted blob with O(1) lazy caching (smallest DEX). */
    PACKED,

    /** Emits encrypted byte[] + per-literal nonce byte[] inline at each call site (no shared blob). */
    BYTECODE
}

/**
 * Gradle DSL configuration for the local StringVault bytecode encryption plugin.
 */
abstract class StringVaultExtension {
    /** Enables or disables string encryption for all Android variants. */
    abstract val enable: Property<Boolean>

    /** Selects the encryption strategy ([EncryptionMode.PACKED] or [EncryptionMode.BYTECODE]). */
    abstract val mode: Property<EncryptionMode>

    /** Package root prefixes whose classes will be encrypted (boundary-matched, e.g. "com.example.app"). */
    abstract val packages: ListProperty<String>

    /**
     * When true on an application module, also instruments dependency AAR/JAR classes matching [packages].
     * Defaults to false to keep builds fast using project-only scope.
     */
    abstract val includeDependencies: Property<Boolean>

    /** Minimum string length to encrypt; defaults to 1 (skips empty strings). */
    abstract val minLength: Property<Int>

    /** Randomizes the generated vault class and decrypt method names per build when true. */
    abstract val randomizeNames: Property<Boolean>

    /** Shorthand for [EncryptionMode.PACKED] inside the Gradle DSL block. */
    val PACKED: EncryptionMode get() = EncryptionMode.PACKED

    /** Shorthand for [EncryptionMode.BYTECODE] inside the Gradle DSL block. */
    val BYTECODE: EncryptionMode get() = EncryptionMode.BYTECODE

    init {
        enable.convention(true)
        mode.convention(EncryptionMode.PACKED)
        packages.convention(emptyList())
        includeDependencies.convention(false)
        minLength.convention(1)
        randomizeNames.convention(true)
    }
}
