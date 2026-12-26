import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 关于页「构建信息」用的两个值：这一次配置的时间，和这一包唯一的 UUID
val buildTime: String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
val buildUuid: String = UUID.randomUUID().toString()

android {
    namespace = "com.foodcam"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.foodcam"
        minSdk = 29
        targetSdk = 34
        versionCode = 120
        versionName = "0.6.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "BUILD_UUID", "\"$buildUuid\"")
    }

    buildFeatures {
        viewBinding = true
        // 关于页要显示真实的编译时间和这一包的 UUID，走 BuildConfig 注入
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // viewModels() + 系统照片选择器（Photo Picker 不需要任何存储权限）
    implementation("androidx.activity:activity-ktx:1.8.2")

    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    // HDR / 夜景这类厂商能力走 CameraX 的 Extensions（设备支持什么由厂商 HAL 决定）
    implementation("androidx.camera:camera-extensions:$camerax")
    // 实况照片：快门后补录一段短视频，和主图合成一封 Motion Photo
    implementation("androidx.camera:camera-video:$camerax")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}








