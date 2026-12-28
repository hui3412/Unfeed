// Only for cloud machines where Maven Central answers 429: uses Google's official mirror instead.
//   ./gradlew -I tools/mirror.init.gradle.kts ...
beforeSettings {
    pluginManagement.repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/"); gradlePluginPortal() }
}
settingsEvaluated {
    listOf(pluginManagement.repositories, dependencyResolutionManagement.repositories).forEach { repos ->
        repos.withType<MavenArtifactRepository>().configureEach {
            if (url.host == "repo.maven.apache.org") setUrl("https://maven-central.storage-download.googleapis.com/maven2/")
        }
    }
}
