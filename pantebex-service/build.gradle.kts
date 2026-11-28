plugins {
    application
    alias(libs.plugins.jib)
}

application {
    mainClass = "de.kalypzo.pantebex.service.Main"
}

dependencies {
    implementation(libs.agora.client)
    implementation(libs.gson)
    implementation(libs.sqlite.jdbc)
    implementation(libs.slf4j.api)
    implementation(libs.jul.to.slf4j)
    runtimeOnly(libs.logback.classic)
    compileOnly(libs.jspecify)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
    testImplementation(libs.awaitility)
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.agora.server)
    testImplementation(libs.pantheon.core)
    testImplementation(libs.adventure.text.serializer.gson) // pantheon-core compiles against it, Paper provides it
    testImplementation(libs.logback.classic)
}

tasks.test {
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow") // sqlite-jdbc loads a native library
}

// Local: jibDockerBuild -> pantebex-service:<version>. CI pushes to ghcr.io via -Djib.to.image/-Djib.to.tags.
jib {
    from { image = "eclipse-temurin:25-jre" }
    to { image = "pantebex-service:${project.version}" }
    container {
        mainClass = "de.kalypzo.pantebex.service.Main"
        ports = listOf("8080")
        volumes = listOf("/data")
        creationTime = "USE_CURRENT_TIMESTAMP"
        // sqlite-jdbc loads native code; the unsafe flag silences grpc-netty's warning on JDK 25
        jvmFlags = listOf("--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow",
            "-XX:MaxRAMPercentage=75")
        labels = mapOf(
            "org.opencontainers.image.source" to "https://github.com/KalypzoSolutions/pantheon-tebex",
            "org.opencontainers.image.title" to "pantebex-service",
            "org.opencontainers.image.description" to "Tebex webhook service: verified webhooks into Agora orders.",
            "org.opencontainers.image.version" to project.version.toString(),
        )
    }
}
