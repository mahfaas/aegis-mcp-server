plugins {
    id("aegis.kotlin-conventions")
    application
}

dependencies {
    implementation(libs.spring.web)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.module.kotlin)

    testImplementation(libs.mockwebserver3)
}

application {
    mainClass = "io.github.mahfaas.aegismcp.eval.MainKt"
}
