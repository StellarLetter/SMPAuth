plugins {
    id("net.fabricmc.fabric-loom") version "1.19-SNAPSHOT"
    id("java")
}

group = "me.stellarletter"
version = "1.3.0"
base {
    archivesName = "SMPAuth"
}

fun prop(name: String): String =
    providers.gradleProperty(name).orNull
        ?: throw GradleException("gradle.properties is missing $name")

val minecraftVersion = prop("minecraft_version")
val loaderVersion = prop("loader_version")
val fabricVersion = prop("fabric_version")
val worldsVersion = prop("worlds_version")
// toolchain is always 25: MC 26.4 class files are 69, and Loom 1.19 also needs JVM 25
val javaVersion = prop("java_version")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion.toInt())
    }
}

repositories {
    mavenCentral()
    // mc-worlds is published on Modrinth; GitHub Packages would need a token.
    maven("https://api.modrinth.com/maven") {
        content { includeGroup("maven.modrinth") }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    implementation("net.fabricmc:fabric-loader:$loaderVersion")
    implementation("net.fabricmc.fabric-api:fabric-api:$fabricVersion")

    // Compile-time only: the server's mods/ folder provides Worlds at runtime.
    compileOnly("maven.modrinth:mc-worlds:$worldsVersion")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = javaVersion.toInt()
    options.compilerArgs.addAll(listOf("-Xlint:-classfile", "-Xlint:-processing", "-Xlint:-deprecation"))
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
    filesMatching("fabric.mod.json") {
        expand(props)
    }
}

// Explicit test-server deploy; `build` never touches a server on its own.
val testServerModsDir = layout.projectDirectory.dir("../../server/26.4-fabric-localtest/mods")

tasks.register<Copy>("deployToTestServer") {
    group = "fabric"
    description = "Copy the built mod jar into the local 26.4 test server mods folder"
    dependsOn(tasks.named("jar"))
    from(tasks.named<Jar>("jar").flatMap { it.archiveFile })
    into(testServerModsDir)
}
