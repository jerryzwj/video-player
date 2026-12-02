plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jerryzwj.videoplayer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jerryzwj.videoplayer"
        minSdk = 26
        targetSdk = 34
        versionCode = 50
        versionName = "1.0.49"
    }

    signingConfigs {
        create("releaseDebugKey") {
            storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("releaseDebugKey")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

dependencies {
    implementation("androidx.core:core:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    // OkHttp：为了能自定义 DNS（绕开运营商把采集域名解析到不通节点的问题），
    // 播放链路也一并换成 OkHttpDataSource，DNS 设置对接口和视频直链同时生效
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    // 单测里的 org.json 是有实现的一套，不然 update 清单解析测不了
    testImplementation("org.json:json:20240303")
}
