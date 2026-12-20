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

// The stand-in for Aegis on its own, for a local demo of the server without the engine.
tasks.register<JavaExec>("stubAegis") {
    group = "application"
    description = "Runs the stand-in for the Aegis REST API (port 8080, or the first argument)."
    mainClass = "io.github.mahfaas.aegismcp.eval.stub.StubAegisMainKt"
    classpath = sourceSets["main"].runtimeClasspath
}
