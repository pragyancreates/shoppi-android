plugins {
    kotlin("jvm") version "2.5.0"
    application
}

kotlin {
    sourceSets {
        main {
            kotlin.srcDir("generated/old")
            kotlin.srcDir("generated/new")
        }
    }
}

application {
    mainClass.set("AnomalyComparisonKt")
}

tasks.withType<JavaExec>().configureEach {
    jvmArgs("-XX:+UseG1GC")
}
