plugins {
    `java-gradle-plugin`
    `maven-publish`
    id("org.jetbrains.kotlin.jvm")
}

val publishGroup = providers.gradleProperty("publishGroup").orElse("com.github.ALEX5402").get()
val publishArtifact = providers.gradleProperty("publishArtifact").orElse("String-fog-Revive").get()
val publishVersion = providers.gradleProperty("publishVersion").orElse("1.0.0").get()

group = publishGroup
version = publishVersion

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
    withJavadocJar()
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

gradlePlugin {
    plugins {
        create("stringfog") {
            id = "io.github.alex5402.stringfog"
            implementationClass = "local.stringfog.plugin.StringVaultPlugin"
            displayName = "StringVault (String-fog-Revive)"
            description = "AGP 9+ / R8 bytecode string obfuscation Gradle plugin with ChaCha20 packed vault and inline XOR bytecode modes."
        }
        create("localAlias") {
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

publishing {
    publications {
        withType<MavenPublication>().configureEach {
            if (name == "pluginMaven") {
                artifactId = publishArtifact
            }
            if (name == "stringfogPluginMarkerMaven") {
                pom.withXml {
                    val dependenciesNode = (asNode().children() as List<*>)
                        .filterIsInstance<groovy.util.Node>()
                        .firstOrNull { it.name().toString().endsWith("dependencies") }
                    dependenciesNode?.children()
                        ?.filterIsInstance<groovy.util.Node>()
                        ?.forEach { dep ->
                            (dep.get("groupId") as? List<*>)
                                ?.filterIsInstance<groovy.util.Node>()
                                ?.forEach { it.setValue(publishGroup) }
                            (dep.get("artifactId") as? List<*>)
                                ?.filterIsInstance<groovy.util.Node>()
                                ?.forEach { it.setValue(publishArtifact) }
                            (dep.get("version") as? List<*>)
                                ?.filterIsInstance<groovy.util.Node>()
                                ?.forEach { it.setValue(publishVersion) }
                        }
                }
            }
            pom {
                name.set("String-fog-Revive")
                description.set("AGP 9+ / R8 bytecode string obfuscation Gradle plugin with ChaCha20 packed vault and inline XOR bytecode modes.")
                url.set("https://github.com/ALEX5402/String-fog-Revive")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("ALEX5402")
                        name.set("ALEX5402")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/ALEX5402/String-fog-Revive.git")
                    developerConnection.set("scm:git:ssh://git@github.com/ALEX5402/String-fog-Revive.git")
                    url.set("https://github.com/ALEX5402/String-fog-Revive")
                }
            }
        }
    }

    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/ALEX5402/String-fog-Revive")
            credentials {
                username = providers.gradleProperty("gpr.user")
                    .orElse(providers.environmentVariable("GITHUB_ACTOR"))
                    .orNull
                password = providers.gradleProperty("gpr.key")
                    .orElse(providers.environmentVariable("GITHUB_TOKEN"))
                    .orNull
            }
        }
        maven {
            name = "LocalBundle"
            url = uri(layout.buildDirectory.dir("maven-repo"))
        }
    }
}

tasks.matching { it.name.contains("LocalAliasPluginMarkerMaven", ignoreCase = true) }.configureEach {
    enabled = false
}
