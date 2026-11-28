plugins {
    application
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
