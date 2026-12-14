plugins {
    kotlin("jvm")
    application
}

application {
    mainClass.set("ru.shagzashagom.ServerKt")
    applicationName = "shag"
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets.main {
        kotlin.srcDir("../app/src/main/java")
        kotlin.include("ru/shagzashagom/Journal.kt", "ru/shagzashagom/AdminModels.kt",
            "ru/shagzashagom/TreatmentAnalytics.kt", "*.kt")
    }
}

tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    implementation("org.json:json:20250517")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
}
