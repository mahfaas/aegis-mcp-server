package io.github.mahfaas.aegismcp.buildlogic

import io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/**
 * Shared setup for every module of the build: Kotlin/JVM on the project toolchain,
 * Spring dependency management with the Boot and Spring AI BOMs, the compiler flags
 * recommended by Spring Initializr, and a JUnit Platform test setup.
 */
class AegisKotlinConventionsPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        with(project) {
            pluginManager.apply("java-library")
            pluginManager.apply("org.jetbrains.kotlin.jvm")
            pluginManager.apply("org.jetbrains.kotlin.plugin.spring")
            pluginManager.apply("io.spring.dependency-management")

            group = "io.github.mahfaas.aegismcp"
            version = "0.1.0-SNAPSHOT"

            extensions.configure(JavaPluginExtension::class.java) {
                toolchain.languageVersion.set(JavaLanguageVersion.of(24))
            }

            extensions.configure(KotlinJvmProjectExtension::class.java) {
                compilerOptions {
                freeCompilerArgs.addAll(
                    "-Xjsr305=strict",
                    "-Xannotation-default-target=param-property",
                    "-Xemit-jvm-type-annotations",
                    // Keep parameter names in the bytecode: framework annotations bind arguments by name.
                    "-java-parameters",
                )
                }
            }

            val libs = extensions.getByType(VersionCatalogsExtension::class.java).named("libs")

            extensions.configure(DependencyManagementExtension::class.java) {
                imports {
                    mavenBom("org.springframework.boot:spring-boot-dependencies:${libs.findVersion("spring-boot").get()}")
                    mavenBom("org.springframework.ai:spring-ai-bom:${libs.findVersion("spring-ai").get()}")
                    mavenBom("io.github.resilience4j:resilience4j-bom:${libs.findVersion("resilience4j").get()}")
                }
            }

            with(dependencies) {
                add("implementation", libs.findLibrary("kotlin-reflect").get())
                add("testImplementation", libs.findLibrary("kotlin-test-junit5").get())
                add("testImplementation", libs.findLibrary("spring-boot-starter-test").get())
                add("testImplementation", libs.findLibrary("mockito-kotlin").get())
                add("testRuntimeOnly", libs.findLibrary("junit-platform-launcher").get())
            }

            tasks.withType(Test::class.java).configureEach {
                useJUnitPlatform()
            }
        }
    }
}
