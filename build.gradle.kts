import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("com.diffplug.spotless") version "8.12.0"
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform")
    id("org.jetbrains.changelog")
}

dependencies {
    testImplementation("junit:junit:4.13.2")

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        intellijIdea("2025.2.6.2")
        testFramework(TestFrameworkType.Platform)
    }
}

spotless {
    java {
        target("src/*/java/**/*.java")
        googleJavaFormat("1.28.0").aosp()
    }
}
