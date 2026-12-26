plugins {
    alias(libs.plugins.androidLibrary)
}

kotlin {
    jvmToolchain(17)
}

android {
    namespace = "androidx.graphics.path"
    compileSdk = 37
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("proguard-rules.pro")
    }

    externalNativeBuild {
        ndkBuild {
            path("src/main/jni/Android.mk")
        }
    }

    flavorDimensions += "default"
    productFlavors {
        create("develop") { dimension = "default" }
        create("soralution") { dimension = "default" }
        create("production") { dimension = "default" }
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
}
