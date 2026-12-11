plugins {
    kotlin("jvm") version "2.4.21"
    application
}
repositories {
    mavenCentral()
    maven("https://jitpack.io") {
        content {
            includeGroup("com.github.MetrolistGroup.innertubex")
            includeGroup("com.github.MetrolistGroup.quackjs")
            includeGroup("com.github.MetrolistGroup")
        }
    }
}
kotlin { jvmToolchain(21) }
application { mainClass.set("amber.bridge.MainKt") }
dependencies {
    implementation("com.github.MetrolistGroup.innertubex:innertubex:v0.11.6")
    implementation("io.ktor:ktor-client-okhttp:3.6.0")
    implementation("io.ktor:ktor-client-content-negotiation:3.6.0")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.0")
}
