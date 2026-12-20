import org.gradle.api.initialization.resolve.RepositoriesMode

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

rootProject.name = "Shoppi"
include(":app", ":benchmark", ":core:model", ":core:designsystem", ":core:database", ":core:data", ":core:scanner", ":feature:auth", ":feature:onboarding", ":feature:settings", ":feature:catalog", ":feature:parties", ":feature:invoices", ":feature:receipts", ":feature:ledgers", ":feature:daybook", ":feature:purchaseorders", ":feature:dashboard", ":feature:analytics", ":feature:cloud")
