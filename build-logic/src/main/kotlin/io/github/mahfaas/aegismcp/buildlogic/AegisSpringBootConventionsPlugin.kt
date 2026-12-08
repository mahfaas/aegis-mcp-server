package io.github.mahfaas.aegismcp.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Setup for runnable Spring Boot applications: everything from the Kotlin
 * conventions plus the Spring Boot Gradle plugin (bootJar, bootRun, ...).
 */
class AegisSpringBootConventionsPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        with(project) {
            pluginManager.apply(AegisKotlinConventionsPlugin::class.java)
            pluginManager.apply("org.springframework.boot")
        }
    }
}
