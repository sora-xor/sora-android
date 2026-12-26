# AndroidX graphics-path 1.0.1 (see README.md). Keep the upstream ABI and
# compile flags while aligning both loadable segments and GNU RELRO to 16 KB.
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := androidx.graphics.path
LOCAL_SRC_FILES := Conic.cpp PathIterator.cpp pathway.cpp
LOCAL_CPPFLAGS := -std=c++17 -O2 -fstack-protector-strong \
    -fno-exceptions -fno-unwind-tables -fno-asynchronous-unwind-tables -fno-rtti \
    -ffast-math -ffp-contract=fast -fvisibility-inlines-hidden -fvisibility=hidden \
    -fomit-frame-pointer -ffunction-sections -fdata-sections \
    -ffile-prefix-map=$(abspath $(LOCAL_PATH)/../../..)=. -ffile-prefix-map=$(abspath $(NDK_ROOT))=/ndk
LOCAL_LDFLAGS := -Wl,--hash-style=both -Wl,--gc-sections -Wl,-Bsymbolic-functions \
    -Wl,-z,relro -Wl,-z,now -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 \
    -Wl,--version-script=$(LOCAL_PATH)/libandroidx.graphics.path.map
LOCAL_ADDITIONAL_DEPENDENCIES := $(LOCAL_PATH)/libandroidx.graphics.path.map
include $(BUILD_SHARED_LIBRARY)
