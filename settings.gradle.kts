pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "personal-health"

include(":app")
include(":core:model")
include(":core:domain")
include(":core:data")
include(":core:security")
include(":core:database")
include(":core:backup")
include(":core:foundation")
