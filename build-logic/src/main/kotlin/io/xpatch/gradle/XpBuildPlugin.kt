package io.xpatch.gradle

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.AndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

class XpBuildPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        val android = project.extensions.findByType(ApplicationExtension::class.java)
            ?: throw IllegalStateException("apply com.android.application before io.xpatch.build")
        val components = project.extensions.findByType(AndroidComponentsExtension::class.java)
            ?: throw IllegalStateException("androidComponents extension is missing")
        project.afterEvaluate {
            val compileSdk = android.compileSdk
                ?: throw IllegalStateException("compileSdk is not set")
            val buildTools = android.buildToolsVersion
                ?: throw IllegalStateException("buildToolsVersion is not set")
            project.registerXpTasks(
                compileSdk,
                buildTools,
                components.sdkComponents.ndkDirectory.map { it.asFile },
            )
        }
    }
}
