subprojects {
    apply(plugin = "java-library")

    group = "de.kalypzo"

    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        mavenLocal()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion = JavaLanguageVersion.of(25)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.add("-parameters")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }
}
