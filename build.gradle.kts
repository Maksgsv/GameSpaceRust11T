buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 8.3.2 supports Gradle 8.5 (min 8.4) and ships lint 31.3.2 with
        // KtAnalysisSessionProvider.getTokenFactory() required by Compose runtime lint.
        classpath("com.android.tools.build:gradle:8.3.2")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22")
    }
}

tasks.register("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}
