plugins {
    id("aegis.kotlin-conventions")
}

dependencies {
    api(libs.micrometer.core)
    api(libs.opentelemetry.api)

    testImplementation(libs.opentelemetry.sdk)
}
