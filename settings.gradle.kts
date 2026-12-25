pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}

rootProject.name = "ComboReader"
include(":app")
include(":tts-api")
include(":ui-api")
include(":book-api")
include(":patch-api")
include(":plugins:qwen-tp")
include(":plugins:system-tts")
include(":plugins:main-ui")
include(":plugins:reader")