plugins {
    id("aegis.kotlin-conventions")
}

dependencies {
    api(libs.micrometer.core)
    api(libs.opentelemetry.api)
    api(project(":aegis-client"))

    testImplementation(libs.opentelemetry.sdk)
}
