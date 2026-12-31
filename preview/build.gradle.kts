plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation("org.json:json:20240303")
}

application {
    mainClass.set("com.viewer360.preview.ExportKt")
}

/** Computes the stored car model again after a change to Ayla.kt. The result is checked in. */
tasks.register<JavaExec>("ayla") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.viewer360.preview.AylaKt")
    args(rootDir.resolve("core/src/main/resources/com/viewer360/core/ayla.bin"))
}

/** Calculates a calibration package exported by the app: -Pfile=package.zip -Pout=directory */
tasks.register<JavaExec>("package") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.viewer360.preview.PackageKt")
    args(rootDir.resolve((findProperty("file") ?: "package.zip").toString()), rootDir.resolve((findProperty("out") ?: "preview/out/package").toString()))
}
