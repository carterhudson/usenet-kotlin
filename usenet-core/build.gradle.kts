import org.gradle.plugins.signing.SigningExtension

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.maven.publish)
}

mavenPublishing {
    publishToMavenCentral()
    // Signs only when a key is configured, so local builds and publishToMavenLocal work without one. Either an
    // in-memory key (signingInMemoryKey, for CI) or the local gpg agent (signing.gnupg.keyName).
    val hasKey = listOf("signingInMemoryKey", "signing.gnupg.keyName").any { providers.gradleProperty(it).isPresent }
    if (hasKey) signAllPublications()
    pom { name = "Usenet core" }
}

if (providers.gradleProperty("signing.gnupg.keyName").isPresent) {
    extensions.configure<SigningExtension> { useGpgCmd() }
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
