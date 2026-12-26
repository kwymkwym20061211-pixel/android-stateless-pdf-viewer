import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val keystoreProperties = Properties().also { props ->
    rootProject.file("signing/keystore.properties").takeIf { it.exists() }
        ?.inputStream()?.use { props.load(it) }
}

android {
    namespace = "boem.dev.statelesspdfviewer"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "boem.dev.statelesspdfviewer"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file(keystoreProperties["storeFile"] as String)
            storePassword = keystoreProperties["storePassword"] as String
            keyAlias = keystoreProperties["keyAlias"] as String
            keyPassword = keystoreProperties["keyPassword"] as String
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        viewBinding = true
    }
    testOptions {
        // pdfbox-android を JVM の単体テストで動かすため、android.jar の呼び出しは既定値を返す
        unitTests.isReturnDefaultValues = true
    }
}

// pdfbox-android はフォント情報などを AAR の assets に持つ。
// JVM の単体テストからも読めるように、クラスパス用の JAR に詰め直す。
val pdfboxAar = configurations.detachedConfiguration(
    dependencies.create("${libs.pdfbox.android.get()}@aar")
)
val pdfboxTestResources = tasks.register<Jar>("pdfboxTestResources") {
    from(zipTree(pdfboxAar.elements.map { it.single() })) {
        include("assets/**")
        eachFile { path = path.removePrefix("assets/") }
        includeEmptyDirs = false
    }
    archiveFileName = "pdfbox-test-resources.jar"
    destinationDirectory = layout.buildDirectory.dir("pdfbox-test-resources")
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)
    testImplementation(libs.junit)
    testRuntimeOnly(files(pdfboxTestResources))
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
