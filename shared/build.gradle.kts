plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "dev.awgproxy.shared"
        compileSdk = 36
        minSdk = 26
        withHostTestBuilder {}
    }
}
