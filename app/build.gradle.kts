plugins {
    id("com.android.application")
    kotlin("android")
}
android {
    namespace = "io.github.superblue6.chargecompanion"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.superblue6.chargecompanion"
        minSdk = 28
        targetSdk = 36
        versionCode = 3
        versionName = "0.1.2"
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
        }
        release {
            if (providers.gradleProperty("chargeCompanionLocalRelease").orNull == "true") {
                applicationIdSuffix = ".local"
            }
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }
    lint { abortOnError = true }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
