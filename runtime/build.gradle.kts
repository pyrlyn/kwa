// The runtime library. No external dependencies.
kotlin {
    // Embedders depend on this module, so its public surface is declared on purpose.
    explicitApi()
    mingwX64 {
        compilations.getByName("main") {
            cinterops.create("windowsWasi") {
                includeDirs(project.file("src/nativeInterop/cinterop"))
            }
        }
    }

    // Keep the Unix host APIs together without including them in the Windows runtime.
    applyDefaultHierarchyTemplate()
    sourceSets {
        val posixMain = create("posixMain") { dependsOn(commonMain.get()) }
        linuxMain.get().dependsOn(posixMain)
        macosMain.get().dependsOn(posixMain)

        val posixTest = create("posixTest") { dependsOn(commonTest.get()) }
        linuxTest.get().dependsOn(posixTest)
        macosTest.get().dependsOn(posixTest)
    }
}
