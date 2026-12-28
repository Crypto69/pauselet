import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Android's own floor: nothing newer than 17 may reach the dexer.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    // The suites the app also runs on a device; see app/build.gradle.kts. What
    // stays in src/test reaches into this module's internals.
    sourceSets.test { kotlin.srcDir("src/sharedTest/kotlin") }
}

sourceSets.test { resources.srcDir("src/sharedTest/resources") }

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test { useJUnit() }
