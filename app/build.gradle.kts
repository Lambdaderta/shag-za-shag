plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val onlineBuild = providers.gradleProperty("shagOnline").orNull == "true"
val serverUrl = if (onlineBuild) {
    val endpoint = providers.gradleProperty("shagServerUrl")
        .orElse(providers.fileContents(rootProject.layout.projectDirectory.file("shag-server.local")).asText)
        .orNull.orEmpty().trim().trimEnd('/')
    require(endpoint.startsWith("https://") && endpoint.length > "https://".length) {
        "Set the HTTPS endpoint in shag-server.local or pass -PshagServerUrl=https://your-host:18443"
    }
    endpoint
} else ""

android {
    if (onlineBuild) sourceSets.getByName("main").res.srcDir("src/online/res")
    namespace = "ru.shagzashagom"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.shagzashagom"
        val demoBuild = providers.gradleProperty("shagDemoBuild").orNull == "true"
        require(!onlineBuild || !demoBuild) { "Choose a single install variant." }
        resValue("string", "shag_server_url", serverUrl)
        if (onlineBuild) applicationIdSuffix = ".online"
        if (demoBuild) {
            applicationIdSuffix = ".demo"
            resValue("string", "shag_demo_label", "Шаг за шагом Демо")
        }
        manifestPlaceholders["shagAppLabel"] = if (demoBuild) "@string/shag_demo_label" else "@string/app_name"
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = if (onlineBuild) "1.5.0" else "1.5.0-local"
        val setupHash = if (onlineBuild) "" else providers.gradleProperty("shagAdminCodeHash").orElse("").get()
        require(setupHash.isEmpty() || setupHash.matches(Regex("[a-f0-9]{64}"))) { "Invalid owner code hash" }
        resValue("string", "shag_admin_setup_hash", setupHash)
        val videoLimit = providers.gradleProperty("shagVideoLimitBytes").orElse("1073741824").get().toLong()
        require(videoLimit > 0) { "Invalid video size limit" }
        resValue("string", "shag_video_limit_bytes", videoLimit.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.all { test ->
            test.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            test.systemProperty("maven.repo.local", rootProject.file(".gradle/robolectric").absolutePath)
            test.jvmArgs(
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/java.io=ALL-UNNAMED",
                "--add-opens=java.base/java.net=ALL-UNNAMED",
                "--add-opens=java.base/java.security=ALL-UNNAMED",
                "--add-opens=java.base/java.text=ALL-UNNAMED",
                "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
