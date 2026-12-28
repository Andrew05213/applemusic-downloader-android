cmake_minimum_required(VERSION 3.25)
project(amdl_lite LANGUAGES C CXX)

set(CMAKE_C_STANDARD 99)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(WRAPPER_SRC "" CACHE PATH "Fetched Wrapper Lite source directory")
set(WRAPPER_PATCHES "" CACHE PATH "Android Wrapper Lite patch headers")
set(AMDL_GO_BRIDGE "" CACHE FILEPATH "Optional Go c-shared bridge library")
if(NOT WRAPPER_SRC OR NOT EXISTS "${WRAPPER_SRC}/lite/lite_main.cpp")
    message(FATAL_ERROR "Run android/scripts/fetch_wrapper_lite.py first")
endif()
if(NOT WRAPPER_PATCHES OR NOT EXISTS "${WRAPPER_PATCHES}/native_service.h")
    message(FATAL_ERROR "WRAPPER_PATCHES must contain native_service.h")
endif()

include(FetchContent)
set(ENABLE_CJSON_TEST OFF CACHE BOOL "" FORCE)
set(ENABLE_CJSON_UTILS OFF CACHE BOOL "" FORCE)
set(ENABLE_TARGET_EXPORT OFF CACHE BOOL "" FORCE)
set(ENABLE_CUSTOM_COMPILER_FLAGS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
FetchContent_Declare(
    cjson
    GIT_REPOSITORY https://github.com/DaveGamble/cJSON.git
    GIT_TAG v1.7.19
)
FetchContent_MakeAvailable(cjson)

set(DOBBY_BUILD_TEST OFF CACHE BOOL "" FORCE)
set(DOBBY_GENERATE_SHARED OFF CACHE BOOL "" FORCE)
FetchContent_Declare(
    dobby
    GIT_REPOSITORY https://github.com/BepInEx/Dobby.git
    GIT_TAG 9d271803881f467aabfc24593c7dcaeb710fe861
)
FetchContent_MakeAvailable(dobby)

# The Wrapper SDK calls come from Apple's proprietary libraries, which are
# intentionally absent from the build. Empty SONAME stubs add DT_NEEDED entries
# so an APK carrying legally obtained libraries beside libamdl_lite.so can load
# them; the stubs themselves are never packaged into the APK.
set(AMDL_APPLE_STUB_SOURCE "${CMAKE_CURRENT_BINARY_DIR}/apple_stub.c")
file(WRITE "${AMDL_APPLE_STUB_SOURCE}" "void amdl_apple_stub(void) {}\n")
set(AMDL_APPLE_STUB_TARGETS)
foreach(stub_name IN ITEMS
        androidappmusic storeservicescore mediaplatform CoreFoundation curl)
    set(stub_target "amdl_link_stub_${stub_name}")
    add_library(${stub_target} SHARED "${AMDL_APPLE_STUB_SOURCE}")
    set_target_properties(${stub_target} PROPERTIES
        OUTPUT_NAME "${stub_name}"
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/apple-stubs"
        SKIP_BUILD_RPATH TRUE
    )
    list(APPEND AMDL_APPLE_STUB_TARGETS "${stub_target}")
endforeach()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    enable_language(ASM)
endif()

set(LITE_SOURCES
    ${CMAKE_CURRENT_SOURCE_DIR}/../wrapper_lite_jni.cpp
    ${WRAPPER_SRC}/lite/lite_main.cpp
    ${WRAPPER_SRC}/lite/bridge.cpp
    ${WRAPPER_SRC}/lite/auth.cpp
    ${WRAPPER_SRC}/lite/auth_interaction.cpp
    ${WRAPPER_SRC}/lite/auth_sdk_interaction.cpp
    ${WRAPPER_SRC}/lite/playback.cpp
    ${WRAPPER_SRC}/lite/native_batch_http.cpp
    ${WRAPPER_SRC}/lite/tokens.cpp
    ${WRAPPER_SRC}/lite/apple_api.cpp
)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    list(APPEND LITE_SOURCES ${WRAPPER_SRC}/lite/arm64_sret.S)
endif()

add_library(amdl_lite SHARED ${LITE_SOURCES})
target_include_directories(amdl_lite PRIVATE
    ${WRAPPER_SRC}/lite
    ${WRAPPER_SRC}
    ${WRAPPER_PATCHES}
    ${cjson_SOURCE_DIR}
    ${dobby_SOURCE_DIR}/include
)
target_compile_definitions(amdl_lite PRIVATE LITE_RELEASE)
target_compile_options(amdl_lite PRIVATE -Wno-unused-variable -Wno-unused-parameter -Wno-sign-compare)
target_link_libraries(amdl_lite PRIVATE cjson dobby log dl)
if(AMDL_GO_BRIDGE AND EXISTS "${AMDL_GO_BRIDGE}")
    add_library(amdl_go_bridge SHARED IMPORTED)
    set_target_properties(amdl_go_bridge PROPERTIES
        IMPORTED_LOCATION "${AMDL_GO_BRIDGE}"
        IMPORTED_NO_SONAME TRUE
    )
    target_compile_definitions(amdl_lite PRIVATE AMDL_HAVE_BRIDGE=1)
    target_link_libraries(amdl_lite PRIVATE amdl_go_bridge)
endif()
target_link_libraries(amdl_lite PRIVATE ${AMDL_APPLE_STUB_TARGETS})
set_target_properties(amdl_lite PROPERTIES SKIP_BUILD_RPATH TRUE BUILD_RPATH "")
target_link_options(amdl_lite PRIVATE
    -Wl,--no-as-needed
    -Wl,--unresolved-symbols=ignore-in-object-files
    -Wl,--allow-shlib-undefined
    -Wl,-z,max-page-size=16384
)
