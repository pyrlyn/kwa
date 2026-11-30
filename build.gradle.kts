plugins {
    kotlin("multiplatform") version "2.4.21" apply false
}

subprojects {
    group = "pyrlyn.kwa"
    pluginManager.apply("org.jetbrains.kotlin.multiplatform")
    configure<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension> {
        // The hosts CI runs on. KWA is a Kotlin/Native program, so there is no JVM target.
        macosArm64()
        linuxX64()
        compilerOptions { allWarningsAsErrors.set(true) }
        sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
    }
}
