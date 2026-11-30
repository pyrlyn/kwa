import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

// The `kwa` command-line tool.
kotlin {
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.executable {
            baseName = "kwa"
            entryPoint = "kwa.cli.main"
        }
    }
    sourceSets.commonMain.dependencies { implementation(project(":runtime")) }
}
