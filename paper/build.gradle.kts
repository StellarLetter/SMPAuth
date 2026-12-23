plugins {
    java
}

group = "me.stellarletter"
version = "2.2.7"

base {
    archivesName = "SMPAuth-Paper"
}

// Paper 26.4 requires Java 25; reuse the repository root wrapper (`gradlew.bat -p paper build`).
val javaVersion = 25
val paperApiVersion = "26.4.build.71-alpha"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    // Login-phase packet interception (PacketEvents plugin is installed on the server at runtime).
    compileOnly("com.github.retrooper:packetevents-spigot:2.15.1")
    // Optional SkinsRestorer integration: the API classes are supplied at runtime by the installed plugin.
    compileOnly("net.skinsrestorer:skinsrestorer-api:15.12.6")
    compileOnly("com.google.code.gson:gson:2.15.0")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("com.google.code.gson:gson:2.15.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

// Reuse the Minecraft-free crypto/ and data/ packages from the Fabric project source tree.
// The Fabric platform layer (auth/client/mixin/net/ui and the mod entrypoints) is excluded.
sourceSets {
    main {
        java {
            srcDir("../src/main/java")
            exclude(
                "me/stellarletter/smpauth/SMPAuth.java",
                "me/stellarletter/smpauth/AuthCommands.java",
                "me/stellarletter/smpauth/AuthRuntime.java",
                "me/stellarletter/smpauth/SMPAuthServer.java",
                "me/stellarletter/smpauth/auth/AuthCommandPolicy.java",
                "me/stellarletter/smpauth/auth/AuthManager.java",
                "me/stellarletter/smpauth/auth/AuthSettings.java",
                "me/stellarletter/smpauth/client/**",
                "me/stellarletter/smpauth/mixin/**",
                "me/stellarletter/smpauth/net/**",
                "me/stellarletter/smpauth/ui/**",
            )
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = javaVersion
    options.compilerArgs.addAll(listOf("-Xlint:-classfile", "-Xlint:-processing"))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
    }
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}
