plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.biker82.picplain"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.biker82.picplain"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Hier nur mit dem Testschlüssel signiert. Die weitergegebene APK wird außerhalb des
            // Repositorys mit dem eigentlichen Schlüssel neu signiert.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// Die Oberfläche kommt aus der index.html im Hauptordner
val webAssets by tasks.registering(Exec::class) {
    workingDir = rootDir
    commandLine("python3", "web/build_web.py")
    inputs.files("../../index.html", "../web/build_web.py", "../web/app.js")
    outputs.dir("src/main/assets")
}
tasks.named("preBuild") { dependsOn(webAssets) }

dependencies {
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.webkit:webkit:1.14.0")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core-ktx:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
