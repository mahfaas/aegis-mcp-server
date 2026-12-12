plugins {
    id("aegis.kotlin-conventions")
    alias(libs.plugins.kotlin.jpa)
}

dependencies {
    implementation(libs.spring.boot.starter.validation)
}
