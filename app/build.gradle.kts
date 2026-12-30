plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.aboutlibraries)
}

val milewageVersion: String = providers.fileContents(
    rootProject.layout.projectDirectory.file("VERSION"),
).asText.get().trim()

val maxVersionCode = 2_100_000_000
val milewageVersionCode: Int = providers.environmentVariable("MILEWAGE_VERSION_CODE").orNull
    .let { raw ->
        if (raw.isNullOrEmpty()) return@let 1
        val n = raw.toIntOrNull()
        require(raw.all(Char::isDigit) && n != null && n in 1..maxVersionCode) {
            "MILEWAGE_VERSION_CODE must be a whole number from 1 to $maxVersionCode, got \"$raw\""
        }
        n
    }

val keystorePath: String? = providers.environmentVariable("MILEWAGE_KEYSTORE_PATH").orNull?.takeIf { it.isNotBlank() }
val enableAbiSplits: Boolean = providers.gradleProperty("milewage.splits").orNull == "true"

android {
    namespace = "app.milewage.phone"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        // Standalone public edition package ID: installs side-by-side with self-hosted app.milewage.phone.
        applicationId = "app.milewage.standalone"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = milewageVersionCode
        versionName = milewageVersion
    }

    splits {
        abi {
            isEnable = enableAbiSplits
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = providers.environmentVariable("MILEWAGE_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("MILEWAGE_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("MILEWAGE_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        debug {
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystorePath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            if (System.getProperty("user.home").orEmpty().contains(' ')) {
                it.systemProperty("maven.repo.local", rootDir.resolve(".gradle/robolectric-m2").absolutePath)
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

// Strict de-Googled manifest & dependency policy: zero Camera, zero Play Services/Firebase/ML Kit.
val policyPermissions = setOf(
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_LOCATION",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.POST_PROMOTED_NOTIFICATIONS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "app.milewage.standalone.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
)
val policyForbiddenGroups = listOf("com.google.android.gms", "com.google.firebase", "com.google.mlkit", "com.google.android.play")

abstract class PolicyCheck : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val allowedPermissions: SetProperty<String>

    @get:Input
    abstract val runtimeModules: ListProperty<String>

    @get:Input
    abstract val forbiddenGroups: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val xml = mergedManifest.get().asFile.readText()
        val requested = Regex("""<uses-permission(?:-sdk-23)?\b[^>]*>""").findAll(xml)
            .map { it.value }
            .filterNot { "tools:node=\"remove\"" in it }
            .mapNotNull { Regex("""android:name="([^"]+)"""").find(it)?.groupValues?.get(1) }
            .toSortedSet()
        val extra = requested - allowedPermissions.get()
        val google = runtimeModules.get().filter { m -> forbiddenGroups.get().any { m.startsWith("$it:") || m.startsWith("$it.") } }
        report.get().asFile.writeText((requested.map { "permission $it" } + google.map { "forbidden $it" }).joinToString("\n"))
        if (extra.isNotEmpty() || google.isNotEmpty()) {
            throw GradleException(
                buildString {
                    if (extra.isNotEmpty()) append("Permissions outside the manifest policy: $extra. ")
                    if (google.isNotEmpty()) append("Google Play Services / Firebase on the runtime classpath: $google.")
                },
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar(Char::titlecase)
        val policy = tasks.register<PolicyCheck>("check${name}Policy") {
            mergedManifest.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
            allowedPermissions.set(policyPermissions)
            forbiddenGroups.set(policyForbiddenGroups)
            runtimeModules.set(
                variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root ->
                    val seen = sortedSetOf<String>()
                    val queue = ArrayDeque(listOf(root))
                    while (queue.isNotEmpty()) {
                        queue.removeFirst().dependencies
                            .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                            .forEach { dep -> if (seen.add(dep.selected.id.displayName)) queue.add(dep.selected) }
                    }
                    seen.toList()
                },
            )
            report.set(layout.buildDirectory.file("reports/policy/$name.txt"))
        }
        tasks.matching { it.name == "assemble$name" || it.name == "check" }.configureEach { dependsOn(policy) }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":tracking"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.datetime)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    // Interactive vector street maps on Shift Detail (de-Googled MapLibre Native + OpenFreeMap).
    implementation(libs.maplibre.android)
    implementation(libs.aboutlibraries.core)
    implementation(libs.material.color.utilities)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    debugImplementation(libs.compose.ui.test.manifest)
}
