plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.maven.publish)
}

mavenPublishing {
    publishToMavenCentral()
    // Signs only when a key is configured (signingInMemoryKey), so local builds and publishToMavenLocal work without one.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
    pom { name = "Usenet core" }
}

kotlin {
    jvmToolchain(17)
    explicitApi()
}

dependencies {
    api(libs.coroutines.core)
    testImplementation(kotlin("test"))
    testImplementation(libs.coroutines.test)
}
