import org.gradle.api.GradleException
import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

fun readSigningValue(propKey: String, envKey: String, trim: Boolean = true): String? {
    fun normalize(value: String?): String? {
        if (value == null) return null
        val candidate = if (trim) value.trim() else value
        return candidate.takeIf { it.isNotBlank() }
    }
    return normalize(keystoreProps.getProperty(propKey)) ?: normalize(System.getenv(envKey))
}

val releaseStoreFilePath = readSigningValue("storeFile", "KEYSTORE_FILE", trim = true)
val releaseStorePassword = readSigningValue("storePassword", "KEYSTORE_PASSWORD", trim = false)
val releaseKeyAlias = readSigningValue("keyAlias", "KEY_ALIAS", trim = true)
val releaseKeyPassword = readSigningValue("keyPassword", "KEY_PASSWORD", trim = false)

val missingSigningKeys = buildList {
    if (releaseStoreFilePath == null) add("storeFile (or KEYSTORE_FILE)")
    if (releaseStorePassword == null) add("storePassword (or KEYSTORE_PASSWORD)")
    if (releaseKeyAlias == null) add("keyAlias (or KEY_ALIAS)")
    if (releaseKeyPassword == null) add("keyPassword (or KEY_PASSWORD)")
}

val releaseStoreFile = releaseStoreFilePath?.let { path ->
    val raw = File(path)
    if (raw.isAbsolute) raw else rootProject.file(path)
}

val releaseSigningError: String? = when {
    !keystorePropsFile.isFile && missingSigningKeys.size == 4 ->
        "Release signing is not configured. Create keystore.properties at the repository root " +
            "(storeFile, storePassword, keyAlias, keyPassword) or set KEYSTORE_FILE, " +
            "KEYSTORE_PASSWORD, KEY_ALIAS, and KEY_PASSWORD environment variables."
    missingSigningKeys.isNotEmpty() ->
        "Incomplete release signing configuration; missing: ${missingSigningKeys.joinToString(", ")}."
    releaseStoreFile == null || !releaseStoreFile.isFile ->
        "Release keystore file does not exist: ${releaseStoreFile?.path ?: releaseStoreFilePath}"
    else -> null
}

android {
    namespace = "com.agate.gamebooster"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.agate.gamebooster"
        minSdk = 29
        targetSdk = 34
        versionCode = 8
        versionName = "2.0.3-purerust-agate"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a"))
        }
    }

    signingConfigs {
        if (releaseSigningError == null) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("preview") {
            initWith(getByName("release"))
            signingConfig = null
            applicationIdSuffix = ".test"
            matchingFallbacks += listOf("release")
        }
        create("unsigned") {
            initWith(getByName("release"))
            signingConfig = null
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.systemProperty("java.library.path", rootProject.file("target/debug").absolutePath)
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

val releaseSigningTaskNames = setOf(
    "assembleRelease",
    "bundleRelease",
    "packageRelease",
    "packageReleaseBundle",
    "signReleaseBundle"
)
val signingError = releaseSigningError
if (signingError != null) {
    val currentProjectPath = project.path
    gradle.taskGraph.whenReady {
        val matched = allTasks.firstOrNull { task ->
            task.project.path == currentProjectPath && task.name in releaseSigningTaskNames
        }
        if (matched != null) {
            throw GradleException("Cannot execute ${matched.path}: $signingError")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.9.0")

    val composeBom = platform("androidx.compose:compose-bom:2024.02.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation("org.json:json:20231013")
}
