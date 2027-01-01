// SORA's cryptography library, built from source in this repository. It replaces the
// jp.co.soramitsu:xcrypto 1.2.8-sora.2 AAR: the Kotlin/Java sources are that release's
// (x-crypto 2346144a plus the SORA security patches), and the sr25519 JNI library is
// built with ndk-build from the in-repo C sources in src/main/jni (see README.md).
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.androidLibrary)
}

kotlin {
    jvmToolchain(17)
}

android {
    namespace = "jp.co.soramitsu.xcrypto"
    compileSdk = 37
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild {
        ndkBuild {
            path("src/main/jni/Android.mk")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        targetSdk = 37
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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
}

/** Builds the signing algorithms of Iroha in src/main/rust: for every ABI, or without an NDK for this computer. */
abstract class BuildNexusSigning : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    @get:Optional
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndk: DirectoryProperty

    @get:Input
    abstract val minSdk: Property<Int>

    @get:Internal
    abstract val script: RegularFileProperty

    @get:Internal
    abstract val cargoTarget: DirectoryProperty

    @get:OutputDirectory
    abstract val libraries: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun build() {
        val out = libraries.get().asFile
        out.deleteRecursively()
        execOperations.exec {
            commandLine("/bin/sh", script.get().asFile.path, out.path, cargoTarget.get().asFile.path)
            if (ndkVersion.isPresent) args(ndk.get().asFile.path, minSdk.get().toString())
        }
    }
}

fun BuildNexusSigning.configureNexusSigning() {
    group = "build"
    sources.from(fileTree("src/main/rust") { exclude("target/**") })
    script.set(layout.projectDirectory.file("src/main/rust/build.sh"))
    cargoTarget.set(layout.buildDirectory.dir("nexus-signing/cargo"))
    minSdk.set(26)
}

androidComponents {
    val ndk = sdkComponents.ndkDirectory
    onVariants { variant ->
        val task = tasks.register<BuildNexusSigning>("buildNexusSigning${variant.name.replaceFirstChar(Char::uppercase)}") {
            configureNexusSigning()
            ndkVersion.set(libs.versions.ndk)
            this.ndk.set(ndk)
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(task, BuildNexusSigning::libraries)
    }
}

// The JVM tests of the wallet load the same library, built for this computer.
tasks.register<BuildNexusSigning>("buildNexusSigningHost") {
    configureNexusSigning()
    libraries.set(layout.buildDirectory.dir("nexus-signing/host"))
}

dependencies {
    api(libs.bcprovDep)
    // web3j asks for jackson 2.10; align with the version the app ships, as :common does.
    api(platform(libs.jackson.bom))
    api(libs.web3jCryptoDep) {
        // The wallet uses BouncyCastle jdk18on everywhere (the app excludes jdk15on too).
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
    }
    implementation(libs.lz4JavaDep)

    testImplementation(libs.junitDep)
}
