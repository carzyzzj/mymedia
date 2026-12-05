plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val geckoViewVersion = "143.0.20251003115653"
val compatAbi = (project.findProperty("compatAbi") as? String)
    ?.takeIf { it.isNotBlank() }
    ?: "armeabi-v7a"

android {
    namespace = "com.cctv.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cctv.tv"
        minSdk = 21
        targetSdk = 35
        versionCode = 6
        versionName = "1.3.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "engine"
    productFlavors {
        create("lite") {
            dimension = "engine"
            // 目标盒子（Amlogic S905L3AB）只有 32 位用户态，只打包 armeabi-v7a
            ndk { abiFilters += "armeabi-v7a" }
        }
        create("compat") {
            dimension = "engine"
        }
    }

    // compat 变体默认关闭：GeckoView 只有 arm64，32 位盒子上装不了。
    // 需要时用 -PwithCompat=true 打开。
    val withCompat = (project.findProperty("withCompat") as? String)?.toBoolean() ?: false

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (signingConfigs.getByName("release").storeFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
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

    buildFeatures {
        viewBinding = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    androidComponents {
        beforeVariants(selector().all()) { variant ->
            val isCompat = variant.productFlavors.any { it.second == "compat" }
            if (isCompat && !withCompat) {
                variant.enable = false
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("io.coil-kt:coil:2.7.0")

    "compatImplementation"("org.mozilla.geckoview:geckoview-$compatAbi:$geckoViewVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
