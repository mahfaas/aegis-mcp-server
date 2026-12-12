plugins {
    id("aegis.kotlin-conventions")
}

dependencies {
    api(libs.spring.web)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.retry)

    testImplementation(libs.mockwebserver3)
}
