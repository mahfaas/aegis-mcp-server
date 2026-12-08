plugins {
    `kotlin-dsl`
}

group = "io.github.mahfaas.aegismcp.buildlogic"

dependencies {
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.spring.boot.gradle.plugin)
    compileOnly(libs.spring.dependency.management.plugin)
}

gradlePlugin {
    plugins {
        register("aegisKotlinConventions") {
            id = "aegis.kotlin-conventions"
            implementationClass = "io.github.mahfaas.aegismcp.buildlogic.AegisKotlinConventionsPlugin"
        }
        register("aegisSpringBootConventions") {
            id = "aegis.spring-boot-conventions"
            implementationClass = "io.github.mahfaas.aegismcp.buildlogic.AegisSpringBootConventionsPlugin"
        }
    }
}
