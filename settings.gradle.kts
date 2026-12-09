pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
// Fail closed before any dependency resolution; no stale cache or local shared library.
val syncPython = providers.environmentVariable("NOUS_PYTHON").orElse(
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3"
)
val verification = providers.exec {
    workingDir(rootDir)
    commandLine(syncPython.get(), "tools/sync_design_system.py", "--verify")
    isIgnoreExitValue = true
}
check(verification.result.get().exitValue == 0) {
    "NOUS Design System pre-build verification failed: " + verification.standardError.asText.get().trim()
}
val requestedApk = gradle.startParameter.taskNames.any {
    val task = it.substringAfterLast(':').lowercase()
    task.startsWith("assemble") || task.startsWith("bundle") || task.startsWith("package") ||
        task.startsWith("install") || task.startsWith("connected") || task == "build"
}
check(!requestedApk || gradle.startParameter.isRefreshDependencies) {
    "APK builds require --refresh-dependencies."
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository {
                maven {
                    url = uri("https://maven.pkg.github.com/felipeolimadev/Design-System-NOUS")
                    credentials {
                        username = providers.environmentVariable("NOUS_PACKAGES_USER").orElse(providers.gradleProperty("gpr.user")).orElse(providers.environmentVariable("GITHUB_ACTOR")).orNull
                        password = providers.environmentVariable("NOUS_PACKAGES_TOKEN").orElse(providers.gradleProperty("gpr.key")).orElse(providers.environmentVariable("GITHUB_TOKEN")).orNull
                    }
                }
            }
            filter { includeGroup("com.felipeserver.nous") }
        }
    }
}

rootProject.name = "NOUS-Camera"
include(":app")
