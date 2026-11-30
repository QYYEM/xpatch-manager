plugins {
    `java-gradle-plugin`
    kotlin("jvm") version "2.4.10"
}

repositories {
    google()
    mavenCentral()
}

dependencies {
    compileOnly(gradleApi())
    compileOnly("com.android.tools.build:gradle:9.1.0")
}

configurations.all {
    resolutionStrategy {
        force("org.jetbrains.kotlin:kotlin-gradle-plugin-api:2.4.10")
    }
}

gradlePlugin {
    plugins {
        register("xpBuild") {
            id = "io.xpatch.build"
            implementationClass = "io.xpatch.gradle.XpBuildPlugin"
        }
    }
}
