import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.koin.compiler)
}

val appVersion = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
val previewLabel = providers.gradleProperty("nextgalleryPreviewLabel").getOrElse("local")

android {
    namespace = "com.syrok0010.nextgallery"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.syrok0010.nextgallery"
        minSdk = 31
        targetSdk = 36
        versionCode = appVersion.getProperty("versionCode").toInt()
        versionName = appVersion.getProperty("versionName")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The key stays outside the repository: ~/.gradle/gradle.properties or ORG_GRADLE_PROJECT_*.
    val releaseStore = providers.gradleProperty("nextgalleryReleaseStoreFile").orNull
    signingConfigs {
        create("preview") {
            storeFile = rootProject.file("tools/ci/preview.p12")
            storePassword = "android"
            keyAlias = "preview"
            keyPassword = "android"
        }
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = providers.gradleProperty("nextgalleryReleasePassword").get()
                keyAlias = "nextgallery"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        val debug = getByName("debug")

        create("automation") {
            initWith(debug)
            applicationIdSuffix = ".automation"
            versionNameSuffix = "-automation"
            matchingFallbacks += "debug"
        }

        release {
            // Without the key the release APK is built unsigned.
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }

        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview-$previewLabel"
            signingConfig = signingConfigs.getByName("preview")
            matchingFallbacks += "release"
        }
    }
    // Equal codes allow installing previews from any branch without a downgrade.
    // The source revision is carried by versionName instead.
    androidComponents.onVariants(androidComponents.selector().withBuildType("preview")) {
        it.outputs.forEach { output -> output.versionCode.set(1) }
    }
    testBuildType = "automation"

    // Test helpers both JVM and instrumentation tests use, such as the loopback HTTP server.
    sourceSets {
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core:media"))
    implementation(libs.kotlinx.collections.immutable)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.media3.inspector)
    implementation(libs.androidx.media3.inspector.frame)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.ui.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.video)
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.annotations)
    implementation(libs.koin.workmanager)
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.coroutines)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.telephoto.zoomable.image.coil3)
    implementation(libs.xmlutil.serialization)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.turbine)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver3)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.okhttp.mockwebserver3)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
    add("automationImplementation", libs.androidx.compose.ui.test.manifest)
    add("automationImplementation", libs.androidx.compose.ui.tooling)
}

// Package boundaries are checked until individual features justify separate Gradle projects.
val verifyFeatureBoundaries = tasks.register("verifyFeatureBoundaries") {
    group = "verification"
    description = "Checks ownership of core, feature and app dependencies."
    val sources = fileTree("src/main/java") { include("**/*.kt") }
    inputs.files(sources)
    doLast {
        val prefix = "com.syrok0010.nextgallery."
        val importPattern = Regex("(?m)^import (com\\.syrok0010\\.nextgallery\\.[\\w.]+)")
        val featureEdges = mutableMapOf<String, MutableSet<String>>()
        sources.forEach { source ->
            val text = source.readText()
            val owner = Regex("(?m)^package (.+)").find(text)!!.groupValues[1]
            val ownerFeature = owner
                .takeIf { it.startsWith(prefix + "feature.") }
                ?.removePrefix(prefix + "feature.")
                ?.substringBefore('.')
            importPattern.findAll(text).forEach { match ->
                val dependency = match.groupValues[1]
                val relativeDependency = dependency.removePrefix(prefix)
                check(
                    !(
                        owner.startsWith(prefix + "core.") &&
                            (
                                dependency.startsWith(
                                    prefix + "feature.",
                                ) ||
                                    dependency.startsWith(prefix + "app.") ||
                                    (
                                        '.' !in relativeDependency &&
                                            relativeDependency != "R" &&
                                            relativeDependency != "BuildConfig"
                                        )
                                )
                        ),
                ) {
                    "${source.name}: core must not depend on $dependency"
                }
                check(
                    !(
                        owner.startsWith(
                            prefix + "feature.",
                        ) &&
                            dependency.startsWith(prefix + "app.")
                        ),
                ) {
                    "${source.name}: app composes features, not the reverse ($dependency)"
                }
                check(
                    !(
                        owner.startsWith(
                            prefix + "feature.viewer",
                        ) &&
                            dependency.startsWith(prefix + "feature.timeline")
                        ),
                ) {
                    "${source.name}: viewer accepts media sequence, not timeline internals"
                }
                check(
                    !(
                        owner.startsWith(
                            prefix + "feature.upload",
                        ) &&
                            dependency.startsWith(prefix + "feature.albums")
                        ),
                ) {
                    "${source.name}: upload runs follow-ups and shows their lines, not album results"
                }
                if (ownerFeature != null && dependency.startsWith(prefix + "feature.")) {
                    val targetFeature = dependency
                        .removePrefix(
                            prefix + "feature.",
                        ).substringBefore('.')
                    if (targetFeature != ownerFeature) {
                        featureEdges.getOrPut(ownerFeature) { mutableSetOf() }.add(targetFeature)
                    }
                }
            }
        }
        val visited = mutableSetOf<String>()
        val path = mutableListOf<String>()
        val active = mutableSetOf<String>()
        fun dfs(node: String) {
            visited += node
            path += node
            active += node
            for (next in featureEdges[node].orEmpty().sorted()) {
                check(next !in active) {
                    val cycle = (path.drop(path.indexOf(next)) + next).joinToString(" -> ")
                    "Circular dependency between feature packages: $cycle"
                }
                if (next !in visited) dfs(next)
            }
            path.removeAt(path.lastIndex)
            active -= node
        }
        for (node in featureEdges.keys.sorted()) {
            if (node !in visited) dfs(node)
        }
    }
}
tasks.named("check") { dependsOn(verifyFeatureBoundaries) }
