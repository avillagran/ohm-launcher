cmake_minimum_required(VERSION 3.22.1)
project(ohmpty LANGUAGES C CXX)

add_library(ohmpty SHARED pty.cpp)
target_compile_features(ohmpty PRIVATE cxx_std_17)
target_compile_options(ohmpty PRIVATE -Wall -Wextra -Werror)

# Rebuild Termux's JNI shim with the current NDK so every packaged native
# library supports Android's 16 KB memory pages. The Maven artifact bundles an
# older 4 KB-aligned libtermux.so that Play rejects for target SDK 35+.
add_library(termux SHARED termux.c)
target_compile_options(termux PRIVATE -Wall -Wextra -Werror)

# t3 native transport: JNI shim over the pinned lib-t3-rust static archive
# (built by tools/build-t3-protocol.sh into prebuilt/<abi>/). The shim
# references the C ABI symbols directly, so the linker pulls what it needs
# from the archive without whole-archive. ABIs without a prebuilt archive are
# skipped entirely; the Kotlin HttpURLConnection fallback covers them.
set(T3_ARCHIVE "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/libt3_protocol.a")
if(EXISTS "${T3_ARCHIVE}")
    add_library(t3jni SHARED t3jni.c)
    target_include_directories(t3jni PRIVATE include)
    target_compile_options(t3jni PRIVATE -Wall -Wextra -Werror)
    add_library(t3protocol STATIC IMPORTED)
    set_target_properties(t3protocol PROPERTIES IMPORTED_LOCATION "${T3_ARCHIVE}")
    target_link_libraries(t3jni PRIVATE t3protocol)
else()
    message(STATUS "t3: sin archive prebuilt para ${ANDROID_ABI}; se omite libt3jni (fallback Kotlin)")
endif()
