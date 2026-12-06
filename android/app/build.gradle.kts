plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

dependencies {
    val cameraXVersion = "1.4.2"
    implementation("androidx.camera:camera-camera2:$cameraXVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraXVersion")
    implementation("io.github.webrtc-sdk:android:125.6422.07")
}

val webProjectDir = rootProject.projectDir.parentFile.resolve("web")
val webDistDir = webProjectDir.resolve("dist")
val generatedAssetsDir = layout.buildDirectory.dir("generated/assets")

val buildWebAssets by tasks.registering(Exec::class) {
    workingDir(webProjectDir)
    commandLine("cmd.exe", "/c", "npm run build")
    inputs.files(
        fileTree(webProjectDir.resolve("src")),
        fileTree(webProjectDir.resolve("public")),
        webProjectDir.resolve("index.html"),
        webProjectDir.resolve("package.json"),
        webProjectDir.resolve("package-lock.json"),
        webProjectDir.resolve("tsconfig.json"),
        webProjectDir.resolve("vite.config.ts"),
    )
    outputs.dir(webDistDir)
}

val packageWebAssets by tasks.registering(Sync::class) {
    dependsOn(buildWebAssets)
    from(webDistDir)
    into(generatedAssetsDir.map { it.dir("web") })
}

android {
    namespace = "com.example.droidfileserver"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // Replace the example application ID before publishing.
        applicationId = "com.example.droidfileserver"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    sourceSets.getByName("main").assets.srcDir(generatedAssetsDir.get().asFile)

    buildTypes {
        release {
            // TODO: Add your own signing config for the release build.
            // Signing with the debug keys for now, so `flutter run --release` works.
            signingConfig = signingConfigs.getByName("debug")
        }

    }
}

tasks.named("preBuild").configure {
    dependsOn(packageWebAssets)
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}
