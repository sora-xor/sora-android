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
}

android {
    namespace = "jp.co.soramitsu.feature_referral_impl"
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
    implementation(project(":core_db"))
    implementation(project(":feature_assets_api"))
    implementation(project(":feature_account_api"))
    implementation(project(":feature_wallet_api"))
    implementation(project(":feature_main_api"))
    implementation(project(":feature_referral_api"))
    implementation(project(":feature_blockexplorer_api"))
    implementation(project(":sorasubstrate"))

    implementation(libs.appcompatDep)
    implementation(libs.materialDep)
    implementation(libs.constraintDep)

    implementation(libs.coroutineAndroidDep)
    implementation(libs.coroutineDep)
    implementation(libs.viewmodelKtxDep)

    implementation(project(":ui-core"))
    implementation(libs.navigationComposeDep)

    implementation(platform(libs.compose.bom))
    implementation(libs.composeConstraintLayoutDep)
    implementation(libs.composeUiDep)
    implementation(libs.composeFoundationDep)
    implementation(libs.composeMaterialDep)
    implementation(libs.composeAnimationDep)
    implementation(libs.composeActivityDep)
    implementation(libs.composeLifecycleDep)
    implementation(libs.composeViewModelDep)
    implementation(libs.composeToolingPreviewDep)
    implementation(libs.composeLiveDataDep)
    debugImplementation(libs.composeToolingDep)

    implementation(libs.roomDep)
    implementation(libs.roomKtxDep)

    implementation(libs.timberDep)

    implementation(project(":xsubstrate"))

    implementation(libs.lifecycleProcessDep)

    implementation(libs.navigationFragmentDep)
    implementation(libs.navigationUiDep)

    implementation(libs.daggerDep)
    ksp(libs.hiltCompilerDep)

    testImplementation(project(":test_data"))
    testImplementation(libs.coroutineTestDep)
    testImplementation(libs.junitDep)
    testImplementation(libs.mockkDep)
    testImplementation(libs.mockitoKotlinDep)
    testImplementation(libs.archCoreTestDep)
}
