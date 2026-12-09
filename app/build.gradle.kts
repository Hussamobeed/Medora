plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

val appVersionNameProp = providers.gradleProperty("appVersionName").orElse("1.0.0")
val appVersionCodeProp = providers.gradleProperty("appVersionCode").map { it.toInt() }.orElse(1)
val githubOwnerProp = providers.gradleProperty("githubOwner").orElse("Hussamobeed")
val githubRepoProp = providers.gradleProperty("githubRepo").orElse("ShelfCurlPDF")

android {
    namespace = "com.shelfcurl.pdf"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.shelfcurl.pdf"
        minSdk = 24
        targetSdk = 34
        versionCode = appVersionCodeProp.get()
        versionName = appVersionNameProp.get()

        buildConfigField("String", "GITHUB_OWNER", "\"${githubOwnerProp.get()}\"")
        buildConfigField("String", "GITHUB_REPO", "\"${githubRepoProp.get()}\"")
    }

    signingConfigs {
        create("shared") {
            val ksPath = System.getenv("KEYSTORE_PATH") ?: providers.gradleProperty("keystorePath").orNull
            storeFile = if (!ksPath.isNullOrBlank()) file(ksPath) else file("shelfcurl.keystore")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: providers.gradleProperty("keystorePassword").orNull ?: "shelfcurl123"
            keyAlias = System.getenv("KEY_ALIAS") ?: providers.gradleProperty("keyAlias").orNull ?: "shelfcurl"
            keyPassword = System.getenv("KEY_PASSWORD") ?: providers.gradleProperty("keyPassword").orNull ?: "shelfcurl123"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("io.coil-kt:coil-svg:2.7.0")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")
}
