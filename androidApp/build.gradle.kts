plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

val releaseVersion = providers.gradleProperty("wgVersion").get()
val parts = releaseVersion.split(".").map(String::toInt)
require(parts.size == 3 && parts.all { it in 0..999 })
val repo = providers.gradleProperty("wgRepository").get()
require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))

android {
    namespace = "dev.awgproxy.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.awgproxy.app"
        minSdk = 26
        targetSdk = 36
        versionCode = parts[0] * 1000000 + parts[1] * 1000 + parts[2]
        versionName = releaseVersion
        buildConfigField("String", "REPOSITORY", "\"$repo\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Keep the separately signed public app installable alongside the original development build.
    buildTypes.getByName("release").applicationIdSuffix = ".release"
    val keyDir = file(System.getProperty("user.home") + "/.android/wgtunnel-signing")
    if (keyDir.resolve("release.p12").isFile) {
        signingConfigs.create("distribution") {
            storeFile = keyDir.resolve("release.p12")
            storePassword = keyDir.resolve("password").readText().trim()
            keyAlias = "wgtunnel"
            keyPassword = storePassword
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("distribution")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    implementation("androidx.compose.material:material-icons-core:1.7.6")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3:1.3.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
}
