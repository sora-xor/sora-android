pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Only the local source projects may supply these dependencies.
        configureEach {
            content {
                excludeModule("androidx.graphics", "graphics-path")
                excludeModule("jp.co.soramitsu", "xcrypto")
                excludeModule("io.emeraldpay.polkaj", "polkaj-scale")
            }
        }
        google()
        mavenCentral()
        exclusiveContent {
            forRepository {
                maven {
                    name = "JitPack"
                    url = uri("https://jitpack.io")
                }
            }
            filter {
                includeModule("com.github.warchant", "ed25519-sha3-java")
                includeModule("com.github.WycliffeAssociates", "jdenticon-kotlin")
            }
        }
    }
}

rootProject.name = "passport-android"
include(":app")
include(":baselineprofile")
include(":common")
include(":common_wallet")
include(":core_db")
include(":demeter")
include(":feature_account_api")
include(":feature_account_impl")
include(":feature_assets_api")
include(":feature_assets_impl")
include(":feature_blockexplorer_api")
include(":feature_blockexplorer_impl")
include(":feature_ecosystem_impl")
include(":feature_main_api")
include(":feature_main_impl")
include(":feature_multiaccount_api")
include(":feature_multiaccount_impl")
include(":feature_polkaswap_api")
include(":feature_polkaswap_impl")
include(":feature_referral_api")
include(":feature_referral_impl")
include(":feature_select_node_api")
include(":feature_select_node_impl")
include(":feature_wallet_api")
include(":feature_wallet_impl")
include(":graphics-path")
include(":xbackup")
include(":xcrypto")
include(":polkaj-scale")
include(":xsubstrate")
include(":ui-core")
include(":sorasubstrate")
include(":test_data")
