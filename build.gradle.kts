plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.maven.publish) apply false
}

// Composite builds substitute this repo by group and name, so set them on the projects, not only the publications.
subprojects {
    group = property("GROUP") as String
    version = property("VERSION_NAME") as String
}
