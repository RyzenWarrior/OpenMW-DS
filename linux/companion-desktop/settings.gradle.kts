// OpenMW-DS bottom screen for desktop Linux (Compose for Desktop).
// Builds Josh's companion sources from app/src/main/java/org/openmw/companion unchanged, on top of
// small desktop stand-ins for the handful of Android APIs they use (src/main/kotlin).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "openmw-ds-bottom"
