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
        maven("https://api.xposed.info/")
        maven("https://repository-cdn.liferay.com/nexus/content/repositories/gradle-plugins/")
    }
}
rootProject.name = "DecimalBatteryXposed"
include(":app")
