plugins {
    id("aegis.kotlin-conventions")
}

dependencies {
    api(libs.spring.web)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.module.kotlin)

    testImplementation(libs.mockwebserver3)
}
