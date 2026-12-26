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
    namespace = "jp.co.soramitsu.feature_assets_impl"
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
    implementation(project(":common_wallet"))
    implementation(project(":core_db"))
    implementation(project(":feature_assets_api"))
    implementation(project(":feature_polkaswap_api"))
    implementation(project(":feature_wallet_api"))
    implementation(project(":feature_account_api"))
    implementation(project(":sorasubstrate"))
    implementation(project(":feature_main_api"))
    implementation(project(":feature_blockexplorer_api"))

    implementation(project(":xsubstrate"))
    implementation(project(":xcrypto"))

    implementation(libs.appcompatDep)
    implementation(libs.materialDep)
    implementation(libs.constraintDep)

    implementation(libs.navigationFragmentDep)


    implementation(libs.timberDep)


    implementation(libs.coilDep)
    implementation(libs.coilComposeDep)

    implementation(libs.workManagerDep)
    implementation(libs.coroutineAndroidDep)
    implementation(libs.coroutineDep)
    implementation(libs.viewmodelKtxDep)
    implementation(libs.runtimeKtxDep)
    implementation(libs.fragmentKtxDep)

    implementation(libs.permissionsRuntimeDep)

    implementation(libs.daggerDep)
    ksp(libs.hiltCompilerDep)
    implementation(libs.hiltWorkManagerDep)
    ksp(libs.hiltWorkManagerCompilerDep)

    implementation(libs.lifecycleProcessDep)

    implementation(libs.roomDep)
    implementation(libs.roomKtxDep)

    implementation(project(":ui-core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.composeUiDep)
    implementation(libs.composeFoundationDep)
    implementation(libs.composeMaterialDep)
    implementation(libs.composeAnimationDep)
    implementation(libs.composeActivityDep)
    implementation(libs.composeViewModelDep)
    implementation(libs.composeToolingPreviewDep)
    implementation(libs.composeLiveDataDep)
    implementation(libs.composeConstraintLayoutDep)
    implementation(libs.composeLifecycleDep)
    debugImplementation(libs.composeToolingDep)
    implementation(libs.navigationComposeDep)

    implementation(libs.zXingCoreDep)
    implementation(libs.zXingEmbeddedDep) {
        artifact {
            type = "aar"
        }
    }

    // Compose UI tests (read-only mode disables Send and Swap). Test-only; the ui-test manifest
    // is already in every debug app through feature_blockexplorer_api.
    debugImplementation(libs.composeUiTestManifestDep)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.composeUiTestJunit4Dep)
    androidTestImplementation(libs.androidxTestExtJunitDep)
    androidTestImplementation(libs.androidxTestEspressoCoreDep)

    testImplementation(project(":test_data"))
    testImplementation(libs.coroutineTestDep)
    testImplementation(libs.junitDep)
    testImplementation(libs.mockkDep)
    testImplementation(libs.mockitoKotlinDep)
    testImplementation(libs.archCoreTestDep)
}
