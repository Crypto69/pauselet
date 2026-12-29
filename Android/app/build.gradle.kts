import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/** The version stamp every platform shares; see scripts/version.sh. */
val stamp: Map<String, String> = providers.exec {
    commandLine("sh", rootDir.resolve("../scripts/version.sh").path)
}.standardOutput.asText.get().lines()
    .filter { "=" in it }
    .associate { it.substringBefore("=") to it.substringAfter("=") }

/**
 * Whether Google Play has accepted Pauselet as an alarm app. If it has, exact
 * alarms are granted automatically. If it has not, build with
 * -Ppauselet.alarmApp=false: the user is then asked, and Settings shows whether
 * they agreed.
 */
val isAlarmApp = providers.gradleProperty("pauselet.alarmApp").getOrElse("true").toBoolean()

/** `always` or `off`, to test the rating sheet or silence it; see RatingPrompter. */
val ratingOverride = providers.gradleProperty("pauselet.rating").getOrElse("")

/** Signing comes from the environment (the release workflow) or not at all. */
val keystorePath: String? = System.getenv("PAUSELET_KEYSTORE")

android {
    namespace = "com.pauselet.pauselet"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "com.pauselet.pauselet"
        minSdk = 26
        targetSdk = 36
        versionCode = stamp.getValue("BUILD_NUMBER").toInt()
        versionName = stamp.getValue("APP_VERSION")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_SHA", "\"${stamp.getValue("GIT_SHA")}\"")
        buildConfigField("String", "RATING_OVERRIDE", "\"$ratingOverride\"")
        manifestPlaceholders["askForExactAlarmsUntil"] = if (isAlarmApp) "32" else "99"
        // There is no way to leave an entry out from here, so the other build
        // names a permission WorkManager brings in anyway.
        manifestPlaceholders["exactAlarmPermission"] =
            if (isAlarmApp) "android.permission.USE_EXACT_ALARM"
            else "android.permission.WAKE_LOCK"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("PAUSELET_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PAUSELET_KEY_ALIAS")
                keyPassword = System.getenv("PAUSELET_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
        animationsDisabled = true
    }

    sourceSets {
        // The importer's patterns and the JSON codec run on a different regex
        // engine and a different runtime here than on the Mac, so the same
        // tests run in both places.
        named("androidTest") {
            kotlin.directories += "../core/src/sharedTest/kotlin"
            resources.directories += "../core/src/sharedTest/resources"
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work.runtime)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.navigation.suite)
    implementation(libs.play.review)
    constraints {
        // Play's libraries ask for one so old that permission requests fail.
        implementation(libs.androidx.fragment)
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.kotlin.test.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.uiautomator)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
