# String-fog-Revive (`io.github.alex5402.stringfog`)

[![CI](https://github.com/ALEX5402/String-fog-Revive/actions/workflows/ci.yml/badge.svg)](https://github.com/ALEX5402/String-fog-Revive/actions/workflows/ci.yml)
[![Release & Publish](https://github.com/ALEX5402/String-fog-Revive/actions/workflows/release.yml/badge.svg)](https://github.com/ALEX5402/String-fog-Revive/actions/workflows/release.yml)
[![JitPack](https://jitpack.io/v/ALEX5402/String-fog-Revive.svg)](https://jitpack.io/#ALEX5402/String-fog-Revive)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE.txt)

A self-contained, offline-capable Android Gradle Plugin (**Plugin ID:** `io.github.alex5402.stringfog`, **JitPack:** `com.github.ALEX5402:String-fog-Revive`, **GitHub Packages:** `com.github.alex5402:string-fog-revive`, local composite alias `local.stringfog`) and demo Android app (`com.example.comicontrol`) built for **AGP 9.5+**, **Gradle 9.8+**, and **R8 / ProGuard**. It encrypts Java/Kotlin string constants at build time using **20-round ChaCha20**, with two selectable bytecode strategies (`PACKED` and `BYTECODE`) and zero external runtime library dependencies.

---

## Requirements and compatibility

- **Android Gradle Plugin**: `9.5+` (uses AGP `AndroidComponentsExtension` & `ScopedArtifacts`)
- **Gradle**: `9.8+` / **JVM Toolchain**: `17+`
- **Gradle script languages**: Kotlin DSL (`.gradle.kts`) and Groovy DSL (`.gradle`).
- **Legacy AGP 8.x**: Groovy configuration examples are included; plugin compatibility with these versions requires separate validation.
- **Supported Android modules**: `com.android.application`, `com.android.library`, `com.android.dynamic-feature`
- **Runtime dependencies**: None — the decryptor class is injected directly into your module bytecode at build time.

---

## How to Add It to Your Android Project

Adding the plugin takes two steps: **(1)** register a plugin repository in `settings.gradle(.kts)` and **(2)** apply and configure `stringVault` in your Android module. Use the Kotlin DSL or Groovy DSL examples according to your existing project; no migration between script languages is required.

> [!NOTE]
> Groovy DSL examples are also provided for older AGP 8.0.x–8.x project layouts (including AGP 8.2.2). The syntax is not a guarantee of binary compatibility: the documented plugin baseline remains AGP 9.5+ / Gradle 9.8+. Use a plugin release explicitly tested against your AGP and Gradle versions.

### Step 1: Add Plugin Repository (`settings.gradle.kts` / `settings.gradle`)

Pick **one** of the four distribution options below:

<details open>
<summary><b>Option A: JitPack (Recommended — Public, No GitHub Token Required)</b></summary>

Because JitPack serves GitHub artifacts under `com.github.ALEX5402:String-fog-Revive`, map the plugin ID `io.github.alex5402.stringfog` in `pluginManagement.resolutionStrategy`.

**Kotlin DSL (`settings.gradle.kts`):**
```kotlin
pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "io.github.alex5402.stringfog") {
                useModule("com.github.ALEX5402:String-fog-Revive:${requested.version}")
            }
        }
    }
}
```

**Groovy DSL (`settings.gradle`):**
```groovy
pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        maven { url 'https://jitpack.io' }
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == 'io.github.alex5402.stringfog') {
                useModule("com.github.ALEX5402:String-fog-Revive:${requested.version}")
            }
        }
    }
}
```

Use tag versions such as `"v1.0.0"` on JitPack (no separate `dependencies {}` entry needed).

</details>

<details>
<summary><b>Option B: GitHub Packages (Direct Plugin Marker, Requires GitHub Read Token)</b></summary>

GitHub Packages hosts both `com.github.alex5402:string-fog-revive` and the Gradle plugin marker `io.github.alex5402.stringfog:io.github.alex5402.stringfog.gradle.plugin`, so no `resolutionStrategy` block is needed.

**1. Provide credentials** (GitHub Packages requires authentication even for public repositories). Add a classic PAT with `read:packages` scope to **`~/.gradle/gradle.properties`** (never commit tokens to git):
```properties
gpr.user=YOUR_GITHUB_USERNAME
gpr.key=ghp_YOUR_READ_PACKAGES_TOKEN
```
*(In CI, it automatically falls back to `G_ACTOR` and `G_TOKEN` environment variables.)*

**2. Register the repository in `settings.gradle.kts`:**
```kotlin
pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        maven("https://maven.pkg.github.com/alex5402/string-fog-revive") {
            credentials {
                username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("G_ACTOR")
                password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("G_TOKEN")
            }
        }
    }
}
```

Use semantic version `"1.0.0"` (without leading `v`) when consuming from GitHub Packages.

</details>

<details>
<summary><b>Option C: Offline GitHub Release Bundle (Zero Internet at Build Time)</b></summary>

1. Download `String-fog-Revive-1.0.0-maven-repo.zip` from [GitHub Releases](https://github.com/ALEX5402/String-fog-Revive/releases/tag/v1.0.0).
2. Extract it into your project at `libs/stringfog-repo/`.
3. Point `settings.gradle.kts` to the local folder:
   ```kotlin
   pluginManagement {
       repositories {
           maven(url = uri(settingsDir.resolve("libs/stringfog-repo")))
           gradlePluginPortal()
           google()
           mavenCentral()
       }
   }
   ```
4. Apply `id("io.github.alex5402.stringfog") version "1.0.0"`.

</details>

<details>
<summary><b>Option D: Local Composite Build (`includeBuild` — Used in This Demo Repo)</b></summary>

To vendor or modify the plugin source directly inside your repository with zero network access:

```kotlin
// settings.gradle.kts
pluginManagement {
    includeBuild("stringfog-build")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
```

Then apply `id("io.github.alex5402.stringfog")` (or `id("local.stringfog")`) without a version in your module build script.

</details>

---

### Step 2: Apply & Configure in Your Module (`app/build.gradle.kts`)

#### Option 1: Kotlin DSL (`app/build.gradle.kts`)

```kotlin
plugins {
    id("com.android.application") // or "com.android.library"
    id("io.github.alex5402.stringfog") version "v1.0.0" // use "1.0.0" for GitHub Packages / Offline Bundle
}

kotlin {
    // Recommended: keeps Kotlin string interpolation ("Bearer $token") on StringBuilder + LDC
    // so interpolated literals are encrypted instead of becoming invokedynamic recipes.
    compilerOptions.freeCompilerArgs.add("-Xstring-concat=inline")
}

stringVault {
    enable.set(true)
    packages.set(listOf("com.yourcompany.yourapp")) // Package(s) to encrypt; empty = all non-excluded classes
    mode.set(PACKED)                              // PACKED (compact ChaCha20 blob) or BYTECODE (inline byte[])
    includeDependencies.set(false)                // Set true on app modules to also encrypt matching AAR/JAR deps
    minLength.set(1)                              // Minimum literal length to encrypt
    randomizeNames.set(true)                      // Random SvXXXXXXXX.<method> per build
}
```

#### Option 2: Groovy DSL (`app/build.gradle`) — older AGP 8.x project layouts

For projects using traditional Groovy Gradle scripts, add or merge the following into your root **`settings.gradle`** (the `pluginManagement` block must come first):

```groovy
pluginManagement {
    repositories {
        google()
        maven { url 'https://jitpack.io' }
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "io.github.alex5402.stringfog") {
                useModule("com.github.ALEX5402:String-fog-Revive:${requested.version}")
            }
        }
    }
}
```

Then add the plugin and configuration to **`app/build.gradle`**. Keep your existing Android plugin declaration and version management intact:

```groovy
plugins {
    id 'com.android.application'
    id 'io.github.alex5402.stringfog' version 'v1.0.0'
}

stringVault {
    enable.set(true)
    packages.set(["com.icontrol"]) // Packages to encrypt; empty = all non-excluded classes
    mode.set(PACKED)               // PACKED (compact ChaCha20 blob) or BYTECODE (inline byte[])
    includeDependencies.set(false) // App modules: true also processes matching AAR/JAR dependencies
    minLength.set(1)               // Minimum literal length to encrypt
    randomizeNames.set(true)       // Random SvXXXXXXXX.<method> per transform execution
}
```

Replace `com.icontrol` with your actual Java/Kotlin package prefix. `v1.0.0` is an example tag; select a published version compatible with your build environment. The property-setter syntax above is intended for Groovy scripts, including legacy project layouts; AGP 8.x runtime compatibility has not been established by this README.

#### Option 3: Version catalog (`gradle/libs.versions.toml`)

```toml
[versions]
stringvault = "v1.0.0" # JitPack; use "1.0.0" for GitHub Packages / offline bundle

[plugins]
stringvault = { id = "io.github.alex5402.stringfog", version.ref = "stringvault" }
```

Apply the alias in your module's existing `plugins` block (works in both Kotlin and Groovy DSL):

```groovy
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.stringvault)
}
```

Use the matching `stringVault` configuration from Option 1 or Option 2 above. A version catalog does not replace the repository configuration in Step 1.


> [!TIP]
> **No `dependencies {}` entry & no ProGuard keep rules needed:** The plugin injects the ChaCha20 decryptor directly into your compiled bytecode (`invokestatic`) without reflection, so you do **not** add an `implementation(...)` library dependency or any manual `-keep` rules for R8/ProGuard.

---

### Step 3: Build & Verify Protection

1. Run your debug or R8 release build (`./gradlew assembleRelease`). The task `:app:fogStringsRelease` runs automatically before R8/DEX packaging.
2. Confirm no plaintext secrets remain in the compiled APK DEX:
   - Open your release APK in Android Studio **Build -> Analyze APK -> `classes.dex`**, or inspect the extracted DEX for your sensitive strings.
3. Exclude non-sensitive classes/functions cleanly by defining any annotation named `@FogIgnore` or `@StringFogIgnore`:
   ```kotlin
   @Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
   @Retention(AnnotationRetention.BINARY)
   annotation class FogIgnore
   ```

---

### Releasing New Versions (Maintainers)

Push a tag matching `v*` (or trigger **Release & Publish** manually via `workflow_dispatch` with e.g. `1.0.0`):

```bash
git tag v1.0.0
git push origin main --tags
```

[release.yml](.github/workflows/release.yml) runs all plugin tests + `:app` Debug/Release R8 builds, publishes `com.github.alex5402:string-fog-revive` and `io.github.alex5402.stringfog.gradle.plugin` to **GitHub Packages**, creates a **GitHub Release** attaching `com.github.ALEX5402:String-fog-Revive` JARs and `String-fog-Revive-<version>-maven-repo.zip`, and warms **JitPack** via [jitpack.yml](jitpack.yml).

---

## High-Level Architecture

```mermaid
flowchart TB
    subgraph BuildLogic["stringfog-build (Included Composite Build)"]
        EXT["StringVaultExtension (stringVault DSL)"]
        PLG["StringVaultPlugin (AGP ScopedArtifact.CLASSES)"]
        TSK["StringVaultTask (fogStringsDebug / fogStringsRelease)"]
        VIS["StringVaultClassVisitor (ASM 9)"]
        COD["ChaCha20Codec (256-bit Key + Nonce + 6-bit Shuffle)"]
        GEN["VaultClassGenerator (Generates SvXXXXXXXX.class)"]
        EXT --> PLG --> TSK
        TSK --> VIS
        VIS --> COD --> GEN
    end

    subgraph AppModule["app (com.example.comicontrol)"]
        SRC["SecretConfig.kt + MainActivity.kt"]
        KOT["kotlinc (-Xstring-concat=inline)"]
        ASM["fogStringsVariant Output (classes.jar)"]
        R8["minifyReleaseWithR8 (Optimization + Obfuscation)"]
        APK["app-debug.apk / app-release-unsigned.apk"]
        SRC --> KOT --> ASM --> R8 --> APK
    end

    TSK -.->|"Transforms matching classes + injects SvXXXXXXXX.class"| ASM
```

---

## `stringVault` Configuration Reference

In [app/build.gradle.kts](app/build.gradle.kts), the `stringVault` block configures how [StringVaultPlugin.kt](stringfog-build/stringfog-gradle-plugin/src/main/kotlin/local/stringfog/plugin/StringVaultPlugin.kt) and [StringVaultExtension.kt](stringfog-build/stringfog-gradle-plugin/src/main/kotlin/local/stringfog/plugin/StringVaultExtension.kt) instrument each Android variant:

```kotlin
stringVault {
    enable.set(true)
    packages.set(listOf("com.example.comicontrol"))
    mode.set(PACKED) // PACKED (compact ChaCha20 blob) or BYTECODE (inline byte[] per literal)
    includeDependencies.set(true)
    minLength.set(1)
    randomizeNames.set(true)
}
```

### What Every Option Does in the Code

| Option | Code Location | Default | What It Controls |
|---|---|---|---|
| `enable.set(true)` | `StringVaultPlugin.wireVariants` | `true` | Master toggle per Android module. If `false`, `onVariants` returns early and registers no `fogStrings<Variant>` transform task. |
| `packages.set(listOf("com.example.comicontrol"))` | `StringVaultClassVisitor.shouldInstrumentClass` | `emptyList()` | Package boundary allowlist (`className.startsWith("$pkg.")`). Always skips `R`, `R$*`, `BuildConfig`, `StringFog`, and `META-INF/*`. Empty list targets all non-excluded classes in scope; blank entries fail configuration. |
| `mode.set(PACKED)` | `StringVaultTask.transform` | `PACKED` | Chooses the [StringEmitter](stringfog-build/stringfog-gradle-plugin/src/main/kotlin/local/stringfog/plugin/StringVaultClassVisitor.kt): `PACKED` (single ChaCha20 packed blob + `AtomicReferenceArray` cache) or `BYTECODE` (per-literal ChaCha20 `byte[]` ciphertext + 8-byte nonce inline in bytecode). |
| `includeDependencies.set(true)` | `StringVaultPlugin.wireVariants` + `StringVaultTask.shouldSkipEntry` | `false` | When `false`, transforms `ScopedArtifacts.Scope.PROJECT` only (fastest builds). When `true` on an `ApplicationExtension`, expands to `ScopedArtifacts.Scope.ALL` so dependency AAR/JAR classes matching `packages` are also encrypted, while stripping `module-info.class` and JAR signatures (`META-INF/*.SF`, `*.RSA`, `*.DSA`, `*.EC`). |
| `minLength.set(1)` | `StringVaultClassVisitor.shouldEncrypt` | `1` | Minimum string length to encrypt (`value.length >= minLength`). `1` skips empty `""` literals; higher values skip short keys/tags. |
| `randomizeNames.set(true)` | `StringVaultTask.transform` | `true` | When `true`, generates a random class `Sv<8-hex>` and method `<a-z><hex>` under `variant.namespace` (for example `com.example.comicontrol.Sv6c1a5a20.b88c`) on each build. When `false`, uses `StringVault.d`. |

### Additional Controls
- **Kotlin concatenation support**: `kotlin { compilerOptions.freeCompilerArgs.add("-Xstring-concat=inline") }` in [app/build.gradle.kts](app/build.gradle.kts) keeps Kotlin string interpolations (such as `"API Base URL: ${SecretConfig.apiBaseUrl}"`) on `StringBuilder` + `LDC` bytecode rather than `invokedynamic`, so [StringVaultClassVisitor.kt](stringfog-build/stringfog-gradle-plugin/src/main/kotlin/local/stringfog/plugin/StringVaultClassVisitor.kt) encrypts them too.
- **Selective opt-out**: Annotating any class or method with `@FogIgnore` or `@StringFogIgnore` (`BINARY` or `RUNTIME` retention, any package) causes `StringVaultClassVisitor` to leave its string literals untouched.

---

## Build-Time Encryption Pipeline

```mermaid
flowchart LR
    A["Compiled Class (.class)"] --> B{"Matches packages and not R/BuildConfig/FogIgnore?"}
    B -- "No" --> C["Stream bytes unchanged to classes.jar"]
    B -- "Yes" --> D["StringVaultClassVisitor"]
    D --> E["Strip static final ConstantValue; init in clinit"]
    D --> F["Replace method/init LDC String literals"]
    E & F --> G{"Selected mode"}
    G -- "PACKED" --> H["PackedStringEmitter: deduplicate + emit ldc encodedId + invokestatic"]
    G -- "BYTECODE" --> I["InlineBytecodeEmitter: ChaCha20 + random 8B nonce to byte[] + invokestatic"]
    H --> J["Build ChaCha20 encrypted blob via VaultClassGenerator.generate"]
    I --> K["VaultClassGenerator.generateInline"]
    J & K --> L["Write SvXXXXXXXX.class into classes.jar"]
```

### Key & Constant Protection ([ChaCha20Codec.kt](stringfog-build/stringfog-gradle-plugin/src/main/kotlin/local/stringfog/plugin/ChaCha20Codec.kt) & [VaultClassGenerator.kt](stringfog-build/stringfog-gradle-plugin/src/main/kotlin/local/stringfog/plugin/VaultClassGenerator.kt))
1. **Per-build 256-bit key**: 8 random 32-bit `int`s generated with `SecureRandom` on each `fogStrings<Variant>` run.
2. **Split/rotated key encoding**: Stored in `<clinit>` as pairs `(keyA[i], keyB[i], rot[i])` and reconstructed via `keyA[i] ^ Integer.rotateLeft(keyB[i], rot[i])`.
3. **Masked ChaCha20 constants**: The RFC 8439 `"expand 32-byte k"` constants (`0x61707865`, `0x3320646e`, `0x79622d32`, `0x6b206574`) are XOR-masked (`chachaMasked[i] ^ chachaMask[i]`) so scanners do not find verbatim ChaCha20 magic constants in DEX.

---

## How Both Modes Encrypt & Decrypt at Runtime

### 1. `PACKED` Mode (Default — Compact Blob + Lazy $O(1)$ Cache)

All unique strings across instrumented classes are encrypted into one contiguous binary blob and encoded with a **per-build shuffled 64-character 6-bit alphabet** (split into `48_000`-character chunks to stay under the JVM `CONSTANT_Utf8` limit):

```text
+----------------------------------+------------------------------+------------------------------+
| Encrypted Header (4 + 4*N bytes) | Encrypted Entry 0 (UTF-8)    | Encrypted Entry N-1 (UTF-8)  |
| ChaCha20(key, n0, n1, hdrSalt)   | ChaCha20(key, n0, n1, 0^s)   | ChaCha20(key, n0, n1, i^s)   |
+----------------------------------+------------------------------+------------------------------+
        |                                                                 ^
        +--> decoded once in SvXXXXXXXX.<clinit>() into offsets[]/lengths[]
```

Call-site IDs are bijectively permuted at build time (`encodedId = ((id ^ idSalt1) * idMult) ^ idSalt2`) and inverted at runtime using `idMultInv` (modular inverse mod $2^{32}$).

```mermaid
sequenceDiagram
    participant App as MainActivity / SecretConfig
    participant Vault as SvXXXXXXXX (Generated Vault)
    participant Cache as AtomicReferenceArray (CACHE)

    Note over Vault: First access triggers clinit once
    Vault->>Vault: Reconstruct 256-bit key k[] and decode shuffled 6-bit chunks into b[]
    Vault->>Vault: Decrypt 4 + 4N header into o[] offsets, l[] lengths, and allocate CACHE[N]

    App->>Vault: b88c(encodedId)
    Vault->>Vault: id = ((encodedId ^ idSalt2) * idMultInv) ^ idSalt1
    Vault->>Cache: CACHE.get(id)
    alt Cache Hit (Repeat Calls)
        Cache-->>Vault: Cached String
        Vault-->>App: Return String in O(1)
    else Cache Miss (First Access of Entry id)
        Cache-->>Vault: null
        Vault->>Vault: ChaCha20(k, n0, n1, id ^ entrySalt) over b[o[id] .. o[id]+l[id]]
        Vault->>Cache: CACHE.compareAndSet(id, null, decrypted)
        Vault-->>App: Return UTF-8 String (other entries remain encrypted)
    end
```

### 2. `BYTECODE` Mode (Per-Literal Inline Ciphertext + Nonce)

Each literal gets an independent random 8-byte nonce `nonce[]` and ChaCha20 ciphertext `cipher[]` embedded directly inside the calling method, with no central string table:

```mermaid
sequenceDiagram
    participant App as MainActivity / SecretConfig
    participant Vault as SvXXXXXXXX (Inline Vault)

    Note over Vault: clinit only reconstructs 256-bit key k[]
    App->>App: Construct inline byte[] cipher and byte[] nonce (8B) via newarray/bastore
    App->>Vault: decryptMethod(cipher, nonce)
    Vault->>Vault: n1 = readIntBE(nonce, 0), n2 = readIntBE(nonce, 4)
    Vault->>Vault: ChaCha20(k, n0, n1, n2) over cipher into out[]
    Vault-->>App: new String(out, StandardCharsets.UTF_8)
```

### `PACKED` vs `BYTECODE` Comparison

| Property | `EncryptionMode.PACKED` | `EncryptionMode.BYTECODE` |
|---|---|---|
| Call-site bytecode | 2 instructions (`ldc` + `invokestatic`, ~5 bytes) | Inline `newarray` + `bastore` loops for `cipher[]` and `nonce[]` |
| Deduplication | Same string across classes shares one encrypted entry | Each occurrence emits its own independent ciphertext & nonce |
| Heap residency | Lazy per-entry decryption + lock-free `AtomicReferenceArray` cache | Decrypted per call (unless stored in `static final` field) |
| Central table | Encrypted packed blob in `SvXXXXXXXX.class` | None; R8 strips a string if its caller class/method is removed |
| Cipher | 20-round ChaCha20 (256-bit build key + per-entry nonce) | 20-round ChaCha20 (256-bit build key + random 8B nonce) |

---

## Code & Runtime Walkthrough (`SecretConfig` -> `MainActivity`)

### 1. Source Code ([SecretConfig.kt](app/src/main/java/com/example/comicontrol/SecretConfig.kt) & [MainActivity.kt](app/src/main/java/com/example/comicontrol/MainActivity.kt))

- [SecretConfig.kt](app/src/main/java/com/example/comicontrol/SecretConfig.kt) defines:
  - `apiBaseUrl = "https://api.example.com/v1/"`
  - `apiKey = "demo-secret-api-key-98765"`
  - `buildAuthHeader(token)` returning `"Bearer " + token`
- [MainActivity.kt](app/src/main/java/com/example/comicontrol/MainActivity.kt) reads all three values at runtime, builds the summary string, renders it on screen with a **Show Toast Again** button, and displays a `Toast.LENGTH_LONG` in `onCreate`.

### 2. Observed Bytecode Transformation (`javap -c -p`)

In `PACKED` mode, `SecretConfig` in `fogStringsDebug/classes.jar` becomes:

```text
public final java.lang.String buildAuthHeader(java.lang.String);
  16: ldc           #81                 // int 1329993939
  18: invokestatic  #80                 // Method com/example/comicontrol/Sv6c1a5a20.b88c:(I)Ljava/lang/String;
  21: invokevirtual #40                 // Method java/lang/StringBuilder.append:(Ljava/lang/String;)Ljava/lang/StringBuilder;
  24: aload_1
  25: invokevirtual #40                 // Method java/lang/StringBuilder.append:(Ljava/lang/String;)Ljava/lang/StringBuilder;
  28: invokevirtual #43                 // Method java/lang/StringBuilder.toString:()Ljava/lang/String;

static {};
  10: ldc           #82                 // int 1010622098
  12: invokestatic  #80                 // Method com/example/comicontrol/Sv6c1a5a20.b88c:(I)Ljava/lang/String;
  15: putstatic     #17                 // Field apiBaseUrl:Ljava/lang/String;
  18: ldc           #83                 // int -144512419
  20: invokestatic  #80                 // Method com/example/comicontrol/Sv6c1a5a20.b88c:(I)Ljava/lang/String;
  23: putstatic     #21                 // Field apiKey:Ljava/lang/String;
```

In `BYTECODE` mode, `SecretConfig.buildAuthHeader` emits inline encrypted `newarray` + `bastore` byte arrays followed by `invokestatic SvXXXXXXXX.<method>([B[B)Ljava/lang/String;`.

### 3. Runtime Execution Flow (`MainActivity` -> Toast)

```mermaid
flowchart LR
    L["App Launch to MainActivity.onCreate"] --> R1["SecretConfig.apiBaseUrl"]
    L --> R2["SecretConfig.apiKey"]
    L --> R3["SecretConfig.buildAuthHeader(apiKey)"]
    R1 & R2 & R3 --> V["SvXXXXXXXX decrypts requested IDs via ChaCha20 (UTF-8)"]
    V --> S["Plaintext in memory at runtime (apiBaseUrl, apiKey, Bearer header)"]
    S --> UI["Displayed in TextView + Toast.LENGTH_LONG"]
```

---

## R8 & ProGuard Support

Because all rewritten calls are direct `invokestatic` references with **no reflection**, **no manual `-keep` rules** are required for either `PACKED` or `BYTECODE`:

```mermaid
flowchart TD
    T["fogStringsRelease (ScopedArtifact.CLASSES)"] --> R["minifyReleaseWithR8 (proguard-android-optimize.txt + rules.keep)"]
    R --> O1["SecretConfig inlined and renamed (SecretConfig to ji)"]
    R --> O2["Generated Vault shrunk and renamed (Svca3c8d7d to zj)"]
    R --> O3["Private Vault init stripped; encrypted blob and ChaCha20 kept"]
    O1 & O2 & O3 --> DEX["app-release-unsigned.apk (classes.dex)"]
```

- Verified in `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/release/app-release-unsigned.apk`: none of `"https://api.example.com/v1/"`, `"demo-secret-api-key-98765"`, `"Bearer "`, `"API Base URL:"`, `"Decrypted Strings (Runtime)"`, `"Show Toast Again"`, or `"expand 32-byte k"` appear in DEX.

> [!IMPORTANT]
> Client-side string encryption protects against static DEX/APK string extraction (such as `strings` or JADX inspection), not dynamic runtime instrumentation (such as Frida or memory dumps). Keep real production API secrets on a backend server.

---

## Project Layout & Verification Commands

```text
demo-stringfog/
├── .github/workflows/
│   ├── ci.yml                                    # Runs plugin tests, publishToMavenLocal, R8 APK build & DEX plaintext check
│   └── release.yml                               # Tag/manual release: GitHub Packages, GitHub Release bundle & JitPack warm-up
├── jitpack.yml                                   # JitPack OpenJDK 21 build publishing plugin & marker to mavenLocal
├── settings.gradle.kts                           # Includes stringfog-build in pluginManagement & :app
├── build.gradle.kts                              # AGP 9.5.3 root build file
├── gradle/libs.versions.toml                     # Version catalog (agp 9.5.3, AndroidX, JUnit)
├── stringfog-build/
│   ├── settings.gradle.kts
│   ├── build.gradle.kts                          # Kotlin JVM 2.4.10
│   └── stringfog-gradle-plugin/
│       ├── build.gradle.kts                      # Registers io.github.alex5402.stringfog + local.stringfog & maven-publish
│       └── src/
│           ├── main/kotlin/local/stringfog/plugin/
│           │   ├── StringVaultExtension.kt       # EncryptionMode + stringVault DSL options
│           │   ├── StringVaultPlugin.kt          # AGP ScopedArtifact.CLASSES wiring
│           │   ├── StringVaultTask.kt            # JAR/dir processing + signature/module-info filter
│           │   ├── StringVaultClassVisitor.kt    # ASM 9 PACKED & BYTECODE emitters + FogIgnore
│           │   ├── ChaCha20Codec.kt              # RFC 8439 ChaCha20, ID cipher, shuffled 6-bit codec
│           │   └── VaultClassGenerator.kt        # Bytecode generator for PACKED & BYTECODE vaults
│           └── test/kotlin/local/stringfog/plugin/
│               └── VaultPluginTest.kt            # ChaCha20 vector, multi-chunk, CheckClassAdapter tests
└── app/
    ├── build.gradle.kts                          # Applies local.stringfog + R8 optimization
    └── src/main/
        ├── AndroidManifest.xml                   # Registers MainActivity as LAUNCHER
        ├── keepRules/rules.keep
        └── java/com/example/comicontrol/
            ├── SecretConfig.kt                   # Encrypted config object + concatenated header builder
            └── MainActivity.kt                   # Displays decrypted values on screen & Toast
```

Run the following offline after all required dependencies and Gradle distributions have been cached:

```powershell
# 1. Run plugin unit tests (RFC 8439 ChaCha20, multi-chunk vault, CheckClassAdapter verification)
.\gradlew.bat --offline -p stringfog-build test --stacktrace

# 2. Publish plugin + marker POM locally (verifies Maven coordinates)
.\gradlew.bat --offline -p stringfog-build :stringfog-gradle-plugin:publishToMavenLocal "-PpublishVersion=1.0.0" --stacktrace

# 3. Build debug APK, R8-minified release APK, and run app unit tests
.\gradlew.bat --offline :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest --stacktrace
```

---

## License

This project is licensed under the **Apache License, Version 2.0** — see [LICENSE.txt](LICENSE.txt) for the full terms and attribution (`Copyright 2016, Megatron King`).
