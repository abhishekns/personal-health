plugins {
    id("com.android.application")
}

android {
    namespace = "com.abhishekns.personalhealth"
    compileSdk = 35
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.abhishekns.personalhealth"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(project(":core:backup"))
    testImplementation(kotlin("test-junit"))
}
