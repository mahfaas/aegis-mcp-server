rootProject.name = "aegis-mcp-server"

pluginManagement {
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

include(
    "aegis-client",
    "security-privacy",
    "observability",
    "mcp-layer",
    "eval-harness",
)
