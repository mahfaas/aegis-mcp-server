plugins {
    id("aegis.spring-boot-conventions")
}

dependencies {
    implementation(project(":aegis-client"))
    implementation(project(":security-privacy"))
    implementation(project(":observability"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.restclient)
    implementation(libs.spring.boot.starter.opentelemetry)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.spring.ai.starter.mcp.server.webmvc)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.resilience4j.ratelimiter)
    implementation(libs.resilience4j.micrometer)
    runtimeOnly(libs.micrometer.registry.prometheus)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.data.jpa.test)
    testImplementation(libs.mockwebserver3)
    // The live evaluation boots the real server and drives it with the harness.
    testImplementation(project(":eval-harness"))
    testRuntimeOnly(libs.h2)
}

tasks.bootJar {
    archiveFileName = "aegis-mcp-server.jar"
}
