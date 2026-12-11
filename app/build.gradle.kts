import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    id("com.android.application")
    id("kotlin-android")
    id("kotlin-parcelize")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.android.compose.screenshot") version "0.0.1-alpha13"
}
apply(plugin = "dagger.hilt.android.plugin")

val signingBasePath = File(System.getProperty("user.home"), ".config/projects/${ProjectConfig.packageName}")

android {
    compileSdk = ProjectConfig.compileSdk

    defaultConfig {
        applicationId = ProjectConfig.packageName

        minSdk = ProjectConfig.minSdk
        targetSdk = ProjectConfig.targetSdk

        versionCode = ProjectConfig.Version.code
        versionName = ProjectConfig.Version.name

        testInstrumentationRunner = "eu.darken.apl.HiltTestRunner"

        buildConfigField("String", "PACKAGENAME", "\"${ProjectConfig.packageName}\"")
        buildConfigField("String", "VERSION_CODE", "\"${ProjectConfig.Version.code}\"")
        buildConfigField("String", "VERSION_NAME", "\"${ProjectConfig.Version.name}\"")
        buildConfigField(
            "String",
            "SERVER_BASE_URL",
            "\"${project.findProperty("aplServerBaseUrl") ?: "https://api.apl.darken.eu/"}\"",
        )
    }

    signingConfigs {
        create("releaseFoss") {
            setupCredentials(File(signingBasePath, "signing-foss.properties"))
        }
        create("releaseGplay") {
            setupCredentials(File(signingBasePath, "signing-gplay-upload.properties"))
        }
    }

    flavorDimensions.add("version")
    productFlavors {
        create("foss") {
            dimension = "version"
            signingConfig = signingConfigs["releaseFoss"]
            proguardFiles("proguard-foss.pro")
        }
        create("gplay") {
            dimension = "version"
            signingConfig = signingConfigs["releaseGplay"]
        }
    }

    buildTypes {
        val customProguardRules = fileTree(File(projectDir, "proguard")) {
            include("*.pro")
        }
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            proguardFiles(*customProguardRules.toList().toTypedArray())
            proguardFiles("proguard-rules-debug.pro")
        }
        create("beta") {
            lint {
                abortOnError = true
                fatal.add("StopShip")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            proguardFiles(*customProguardRules.toList().toTypedArray())
        }
        release {
            lint {
                abortOnError = true
                fatal.add("StopShip")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            proguardFiles(*customProguardRules.toList().toTypedArray())
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    experimentalProperties["android.experimental.enableScreenshotTest"] = true

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.addAll(
                "-opt-in=kotlin.ExperimentalStdlibApi",
                "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
                "-opt-in=kotlinx.coroutines.FlowPreview",
                "-opt-in=kotlin.time.ExperimentalTime",
                "-opt-in=kotlin.RequiresOptIn",
                "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
                "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
                "-XXLanguage:+PropertyParamAnnotationDefaultTargetMode",
            )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform()
        // Robolectric keeps one android-all jar loaded per SDK the tests pin; 512m ran out on CI
        maxHeapSize = "2g"
        testLogging {
            events("failed")
            exceptionFormat = TestExceptionFormat.FULL
        }
    }

    // Store screenshots show clock times, so render them in one zone on every machine
    tasks.withType<Test>().matching { it.name.endsWith("ScreenshotTest") }.configureEach {
        systemProperty("user.timezone", "Europe/Berlin")
    }

    sourceSets {
        getByName("test") {
            java.srcDir("$projectDir/src/testShared/java")
        }
        getByName("androidTest") {
            java.srcDir("$projectDir/src/testShared/java")
            assets.srcDirs(files("$projectDir/schemas"))
        }
    }
    namespace = "eu.darken.apl"

    ksp {
        arg("room.schemaLocation", "$projectDir/schemas")
    }

    dependenciesInfo {
        // Disables dependency metadata when building APKs (for IzzyOnDroid/F-Droid)
        includeInApk = false
        // Disables dependency metadata when building Android App Bundles (for Google Play)
        includeInBundle = false
    }
}

androidComponents {
    // F-Droid ships one APK for every CPU type, compressing the native libraries keeps its download small
    onVariants(selector().withFlavor("version" to "foss")) { variant ->
        variant.packaging.jniLibs.useLegacyPackaging.set(true)
    }

    onVariants { variant ->
        val buildType = variant.buildType ?: return@onVariants
        if (buildType != "release" && buildType != "beta") return@onVariants

        val formattedVariantName = variant.name
            .replace(Regex("([a-z])([A-Z])"), "$1-$2")
            .uppercase()
        val isGplay = variant.flavorName == "gplay"
        // The gplay APK carries the upload key, not the Play app signing key; mark it so it can't be
        // confused with the installable re-signed APK produced below
        val suffix = if (isGplay) "-UPLOAD" else ""

        val apkFileName = ProjectConfig.packageName +
            "-v${ProjectConfig.Version.name}-${ProjectConfig.Version.code}" +
            "-$formattedVariantName$suffix.apk"
        variant.outputs.single().outputFileName.set(apkFileName)

        // Re-sign with the app signing key so the APK installs over a Play install.
        // Without signing-gplay.properties (e.g. CI) the task does nothing.
        if (isGplay) {
            tasks.register<SignGplayApkTask>("signGplay${buildType.replaceFirstChar { it.uppercase() }}Apk") {
                apkDir.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
                apkName.set(apkFileName)
                signingProps.from(File(signingBasePath, "signing-gplay.properties"))
                sdkDir.set(sdkComponents.sdkDirectory)
                outputDir.set(layout.buildDirectory.dir("outputs/apk_gplay_signed/$buildType"))
            }
        }
    }
}

afterEvaluate {
    tasks.matching { it.name == "assembleGplayBeta" }.configureEach {
        finalizedBy("signGplayBetaApk")
    }
    tasks.matching { it.name == "assembleGplayRelease" }.configureEach {
        finalizedBy("signGplayReleaseApk")
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    addBase()
    addBaseUI()
    addCompose()
    addNavigation3()
    addIO()
    addWorker()
    addHttp()
    addTesting()

    // MockWebServer for testing HTTP interactions
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // Room migration testing
    androidTestImplementation("androidx.room:room-testing:2.8.4")

    implementation("io.coil-kt.coil3:coil:3.2.0")
    implementation("io.coil-kt.coil3:coil-compose:3.2.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.2.0")

    implementation("androidx.core:core-splashscreen:1.0.1")

    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.2.0-alpha01")

    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")

    // Charts
    implementation("com.patrykandpatrick.vico:compose-m3:2.1.2")

    // Native map; the plain android-sdk artifact renders with Vulkan only and crashes without it
    implementation("org.maplibre.gl:android-sdk-opengl:13.6.1")

    // QR code scanning and generation
    implementation("com.google.zxing:core:3.5.3")

    // CameraX
    val cameraxVersion = "1.5.1"
    implementation("androidx.camera:camera-core:${cameraxVersion}")
    implementation("androidx.camera:camera-camera2:${cameraxVersion}")
    implementation("androidx.camera:camera-lifecycle:${cameraxVersion}")
    implementation("androidx.camera:camera-view:${cameraxVersion}")

    // Guava for ListenableFuture
    implementation("com.google.guava:guava:31.1-android")

    // Play subscriptions, the FOSS build ships no billing code
    add("gplayImplementation", "com.android.billingclient:billing-ktx:9.1.0")

    // Screenshot testing
    add("screenshotTestImplementation", platform("androidx.compose:compose-bom:2026.09.00"))
    add("screenshotTestImplementation", "com.android.tools.screenshot:screenshot-validation-api:0.0.1-alpha13")
    add("screenshotTestImplementation", "androidx.compose.ui:ui-tooling")
}
