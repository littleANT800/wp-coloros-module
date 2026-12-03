plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "rocks.gorjan.gokiwp.turnstile"
    compileSdk = 36
    defaultConfig {
        applicationId = "rocks.gorjan.gokiwp.turnstile"
        minSdk = 36
        targetSdk = 36
        versionCode = 14
        versionName = "0.14"
    }
}

dependencies {
    compileOnly("de.robv.android.xposed:api:82")
}
