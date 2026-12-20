plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

subprojects {
    group = "org.kobjects.kobalt26"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}
