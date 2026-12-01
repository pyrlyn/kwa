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
    // CI keeps only the log, so a failing test prints its exception and message, not just its name.
    tasks.withType<AbstractTestTask>().configureEach {
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}
