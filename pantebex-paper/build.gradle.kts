import net.minecrell.pluginyml.paper.PaperPluginDescription

plugins {
    alias(libs.plugins.eldoria.plugin.yml.paper)
}

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(libs.pantheon.api)
    compileOnly(libs.jspecify)

    // MockBukkit needs the Paper build it was made for, not the compile-time paper-api
    testImplementation(libs.mockbukkit)
    testImplementation(libs.paper.api.mockbukkit)
    testImplementation(libs.pantheon.api)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
    testImplementation(libs.logback.classic)
}

tasks.jar {
    archiveFileName = "pantebex-paper.jar"
}

paper {
    name = "Pantebex"
    main = "de.kalypzo.pantebex.paper.PantebexPlugin"
    foliaSupported = true
    authors = listOf("Offensichtlicher @ Kalypzo")
    description = "Delivers Tebex purchases through Pantheon and Agora"
    apiVersion = "26.3"
    generateLibrariesJson = false
    serverDependencies {
        register("Pantheon") {
            load = PaperPluginDescription.RelativeLoadOrder.BEFORE
            required = true
            joinClasspath = true
        }
    }
}
