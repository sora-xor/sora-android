plugins {
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    id("kotlin-parcelize")
    alias(libs.plugins.kover)
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        freeCompilerArgs.add("-Xstring-concat=inline")
    }
}

android {
    namespace = "jp.co.soramitsu.feature_multiaccount_impl"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        multiDexEnabled = true
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        targetSdk = 37
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        viewBinding = true
        compose = true
    }

    flavorDimensions += listOf("default")

    productFlavors {
        create("develop") {
            dimension = "default"
        }

        create("soralution") {
            dimension = "default"
        }

        create("production") {
            dimension = "default"
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
            )
        }
    }

    sourceSets {
        getByName("test").kotlin.directories.add(rootProject.file("common/src/foundationRule/java").absolutePath)
        getByName("test").kotlin.directories.add(rootProject.file("common/src/foundationTest/java").absolutePath)
    }
}

dependencies {

    implementation(project(":common"))
    implementation(project(":feature_assets_api"))
    implementation(project(":feature_account_api"))
    implementation(project(":feature_wallet_api"))
    implementation(project(":feature_multiaccount_api"))
    implementation(project(":feature_main_api"))
    implementation(project(":sorasubstrate"))

    implementation(libs.timberDep)

    implementation(project(":xcrypto"))
    implementation(project(":xsubstrate"))

    implementation(libs.appcompatDep)
    implementation(libs.materialDep)
    implementation(libs.constraintDep)

    implementation(libs.coroutineAndroidDep)
    implementation(libs.coroutineDep)
    implementation(libs.viewmodelKtxDep)

    implementation(project(":ui-core"))

    implementation(libs.coilDep)
    implementation(libs.coilComposeDep)

    implementation(libs.lifecycleProcessDep)

    implementation(libs.navigationFragmentDep)
    implementation(libs.navigationUiDep)

    implementation(project(":ui-core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.composeUiDep)
    implementation(libs.composeFoundationDep)
    implementation(libs.composeMaterialDep)
    implementation(libs.composeActivityDep)
    implementation(libs.composeLifecycleDep)
    implementation(libs.composeViewModelDep)
    implementation(libs.composeToolingPreviewDep)
    implementation(libs.composeConstraintLayoutDep)
    implementation(libs.composeLiveDataDep)
    implementation(libs.navigationComposeDep)

    implementation(project(":xbackup"))
    // The phone's screen lock confirms a repair when the stored PIN cannot be read (already
    // used by :app and :feature_main_impl).
    implementation(libs.biometricDep)
    debugImplementation(libs.composeToolingDep)

    implementation(libs.daggerDep)
    implementation(libs.hiltNavComposeDep)
    ksp(libs.hiltCompilerDep)

    testImplementation(libs.coroutineTestDep)
    testImplementation(libs.junitDep)
    testImplementation(libs.mockkDep)
    testImplementation(libs.mockitoKotlinDep)
    testImplementation(libs.archCoreTestDep)
}
