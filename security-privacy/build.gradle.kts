plugins {
    id("aegis.kotlin-conventions")
    alias(libs.plugins.kotlin.jpa)
}

dependencies {
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.module.kotlin)

    testImplementation(libs.spring.boot.starter.data.jpa.test)
    testRuntimeOnly(libs.h2)
}
