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
    implementation(libs.spring.boot.starter.opentelemetry)
    implementation(libs.spring.ai.starter.mcp.server.webmvc)
    implementation(libs.jackson.module.kotlin)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(libs.spring.boot.starter.webmvc.test)
}

tasks.bootJar {
    archiveFileName = "aegis-mcp-server.jar"
}
