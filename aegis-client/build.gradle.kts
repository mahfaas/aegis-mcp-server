plugins {
    id("aegis.kotlin-conventions")
}

dependencies {
    api(libs.spring.web)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.module.kotlin)
    // The policy exposes the registries of the retry and the breaker, so their types are part of this module's API.
    api(libs.resilience4j.circuitbreaker)
    api(libs.resilience4j.retry)

    testImplementation(libs.mockwebserver3)
}
