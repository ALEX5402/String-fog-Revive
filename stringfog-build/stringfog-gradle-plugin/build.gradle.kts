plugins {
    `java-gradle-plugin`
    id("org.jetbrains.kotlin.jvm")
}

group = "local.stringfog"
version = "1.0.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

gradlePlugin {
    plugins {
        create("stringfog") {
            id = "local.stringfog"
            implementationClass = "local.stringfog.plugin.StringVaultPlugin"
        }
    }
}

dependencies {
    compileOnly(gradleApi())
    compileOnly("com.android.tools.build:gradle-api:9.5.3")
    implementation("org.ow2.asm:asm:9.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.ow2.asm:asm-util:9.9")
}
