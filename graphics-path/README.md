# AndroidX graphics-path 1.0.1

This module builds the AndroidX path iterator for Compose. It replaces the local
Maven overlay of `androidx.graphics:graphics-path:1.0.1`. On Android versions below
API 34 the iterator uses JNI. Newer devices also need the native library to convert
conics.

## Source

The four Kotlin files, the JNI implementation, headers, linker export map and
consumer ProGuard rules are unchanged from
[AndroidX graphics-path at 8a05a22](https://android.googlesource.com/platform/frameworks/support/+/8a05a22af450d589ef911d772a001a49dcb05b71/graphics/graphics-path/).
The upstream commit is unsigned. The
[Apache 2.0 license](src/main/resources/META-INF/androidx/graphics/graphics-path/LICENSE.txt)
comes from the root of the same checkout and travels with the library's resources.
Only its trailing blank line was removed.

| Input | Git tree or SHA-256 |
| --- | --- |
| Upstream `src/main/java` | `584f6fad3db30a6888921e7af60fdb20826bc67f` |
| Upstream `src/main/cpp` | `27981507de4b994a6e92a9da8d89e5436600f00c` |
| [Google Maven source JAR](https://dl.google.com/dl/android/maven2/androidx/graphics/graphics-path/1.0.1/graphics-path-1.0.1-sources.jar) | `9f1b5995b9577a8876525c3411ebb2a49f9ef0e875f6aec3059e807596dc6ca6` |
| [Google Maven AAR](https://dl.google.com/dl/android/maven2/androidx/graphics/graphics-path/1.0.1/graphics-path-1.0.1.aar) | `8ca4032b6d79b351f0b59ad4b580eddbb9423e1652f7c958830687f1eee2ec03` |

The Kotlin files match the published sources and `proguard-rules.pro` matches
`proguard.txt` in the AAR. The only imported
AndroidX dependency is `androidx.annotation.RequiresApi`, so this module depends
directly on the wallet's existing AndroidX annotation version. Native sources
were moved from `src/main/cpp` to
`src/main/jni`. The wallet's ndk-build files replace CMake and use its pinned
NDK, API 26 minimum and four ABIs. Both the maximum and common ELF page sizes
are set to 16 KB. This also aligns the GNU RELRO boundary that is misaligned in
the upstream 1.0.1 and 1.1.0 binaries.

## Verification

From the repository root, run `python3 scripts/test-vendor-provenance.py` to
check the source inventory against [SOURCES.sha256](SOURCES.sha256). The manifest
covers the imported Kotlin and C++ sources, headers, linker map, license and
consumer ProGuard rules. Review the wallet's Gradle and ndk-build files separately.

Build the release library with `./gradlew :graphics-path:assembleProductionRelease`.
Compare the compiled library's JNI methods and the public Kotlin API with the
Google Maven AAR. The native library name is `libandroidx.graphics.path.so` and
its sole exported entry point is `JNI_OnLoad@@LIBANDROIDX.GRAPHICS.PATH`.

Run `python3 scripts/verify-android-native-16kb.py PATH_TO_APK_OR_AAB` on the
packaged app. Run the following tests on both an API 26–33 device and a 16 KB
device. They check the segment order and coordinates, then convert a circle's
conics to quadratics to exercise native conversion on modern Android.

```sh
./gradlew :common:connectedProductionDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=jp.co.soramitsu.common.util.GraphicsPathTest
```
