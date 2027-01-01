plugins {
    kotlin("jvm")
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":kelemetry-core"))
}

application {
    mainClass.set("io.kelemetry.playground.KelemetryPlaygroundKt")
}
