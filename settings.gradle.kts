pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Nova"
include(
    ":app", ":core", ":ui", ":download-engine", ":media-analyzer", ":video-downloader",
    ":image-downloader", ":platform-adapters", ":database", ":browser", ":settings", ":patch-tool"
)
