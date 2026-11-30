// The runtime library: module model and binary decoder. No dependencies.
kotlin {
    // Embedders depend on this module, so its public surface is declared on purpose.
    explicitApi()
}
