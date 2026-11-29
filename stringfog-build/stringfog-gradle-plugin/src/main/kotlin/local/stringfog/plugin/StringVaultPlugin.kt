package local.stringfog.plugin

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * AGP 9-compatible Gradle plugin that encrypts matching string constants into a packed ChaCha20 vault.
 */
class StringVaultPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        val ext = project.extensions.create("stringVault", StringVaultExtension::class.java)
        var configured = false

        fun configureIfAndroid() {
            if (configured) return
            val android = project.extensions.findByName("android") as? CommonExtension
                ?: throw GradleException("local.stringfog plugin must be applied with an Android plugin")
            configured = true
            wireVariants(project, android, ext)
        }

        project.pluginManager.withPlugin("com.android.application") { configureIfAndroid() }
        project.pluginManager.withPlugin("com.android.library") { configureIfAndroid() }
        project.pluginManager.withPlugin("com.android.dynamic-feature") { configureIfAndroid() }
        project.afterEvaluate {
            if (!configured) {
                throw GradleException("local.stringfog plugin must be applied with an Android plugin")
            }
        }
    }

    private fun wireVariants(
        project: Project,
        android: CommonExtension,
        ext: StringVaultExtension
    ) {
        val components = project.extensions.getByType(AndroidComponentsExtension::class.java)
        components.onVariants { variant ->
            if (!ext.enable.get()) {
                return@onVariants
            }
            val cleanedPackages = ext.packages.get().map(String::trim)
            require(cleanedPackages.none(String::isEmpty)) {
                "stringVault.packages must not contain blank package names"
            }

            val scope = if (android is ApplicationExtension && ext.includeDependencies.get()) {
                ScopedArtifacts.Scope.ALL
            } else {
                ScopedArtifacts.Scope.PROJECT
            }

            val suffix = variant.name.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase() else ch.toString()
            }
            val taskProvider = project.tasks.register("fogStrings$suffix", StringVaultTask::class.java) { task ->
                task.mode.set(ext.mode)
                task.packages.set(cleanedPackages)
                task.vaultPackage.set(variant.namespace)
                task.minLength.set(ext.minLength)
                task.randomizeNames.set(ext.randomizeNames)
            }

            variant.artifacts
                .forScope(scope)
                .use(taskProvider)
                .toTransform(
                    ScopedArtifact.CLASSES,
                    StringVaultTask::allJars,
                    StringVaultTask::allDirectories,
                    StringVaultTask::output
                )
        }
    }
}
