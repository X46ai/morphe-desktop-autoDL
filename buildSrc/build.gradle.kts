plugins {
    java
}

repositories {
    // Hosted runners share IPs and can hit Maven Central rate limits.
    if (System.getenv("GITHUB_ACTIONS") == "true") {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    } else {
        mavenCentral()
    }
    gradlePluginPortal()
}

dependencies {
    implementation("com.gradleup.shadow:shadow-gradle-plugin:9.6.1")
    implementation("com.guardsquare:proguard-gradle:7.10.0")
    implementation("org.jetbrains:annotations:26.1.0")
}
