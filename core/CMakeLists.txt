cmake_minimum_required(VERSION 3.20)
project(aquascan_core VERSION 0.1.0 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

option(AQ_BUILD_TESTS "Build unit tests" ON)
option(AQ_BUILD_TOOLS "Build the aqscan command line tool" ON)
option(AQ_BUILD_JNI "Build the JNI bridge (Android, desktop JVM)" OFF)
option(AQ_SANITIZE "Build with address and undefined behaviour sanitizers" OFF)

if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
  set(CMAKE_BUILD_TYPE Release)
endif()

# zlib: system copy on desktop; Android NDK and iOS SDK ship one too.
find_package(ZLIB REQUIRED)
set(THREADS_PREFER_PTHREAD_FLAG ON)
find_package(Threads REQUIRED)

add_library(aquascan
  src/imgproc.cpp
  src/geometry.cpp
  src/warp.cpp
  src/render.cpp
  src/curve.cpp
  src/pagenet.cpp
  src/detect.cpp
  src/pdf.cpp
  src/jpeg.cpp
  src/capi.cpp
  src/scan_api.cpp
)
target_include_directories(aquascan PUBLIC include)
target_link_libraries(aquascan PRIVATE ZLIB::ZLIB Threads::Threads)
target_compile_definitions(aquascan PRIVATE AQUASCAN_VERSION="${PROJECT_VERSION}")
set_target_properties(aquascan PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)

# Pixel loops are most of the work: Android's release builds default to -O2.
if(NOT MSVC)
  target_compile_options(aquascan PRIVATE $<$<CONFIG:Release,RelWithDebInfo>:-O3>)
endif()

if(MSVC)
  target_compile_options(aquascan PRIVATE /W4)
else()
  target_compile_options(aquascan PRIVATE -Wall -Wextra -Wpedantic -Wshadow)
endif()

# Exploit hardening, on every platform that has it. The NDK turns most of it on
# already; spelled out here so a toolchain change cannot drop it silently
# (scripts/check-apk.py checks the result in the APK).
if(NOT MSVC AND NOT AQ_SANITIZE)
  target_compile_options(aquascan PUBLIC -fstack-protector-strong)
endif()
if(ANDROID OR (UNIX AND NOT APPLE))
  target_link_options(aquascan PUBLIC -Wl,-z,relro -Wl,-z,now -Wl,-z,noexecstack)
endif()

if(AQ_SANITIZE AND NOT MSVC)
  # Without the second option undefined behaviour is only printed, and the tests still pass.
  set(AQ_SANITIZERS -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer)
  add_compile_options(${AQ_SANITIZERS})
  add_link_options(-fsanitize=address,undefined)
  target_compile_options(aquascan PRIVATE ${AQ_SANITIZERS})
  target_link_options(aquascan PUBLIC -fsanitize=address,undefined)
endif()

if(AQ_BUILD_JNI)
  add_library(aquascan_jni SHARED jni/aquascan_jni.cpp jni/scan_jni.cpp)
  if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(aquascan_jni PRIVATE ${JNI_INCLUDE_DIRS})
  endif()
  target_link_libraries(aquascan_jni PRIVATE aquascan)
  if(ANDROID)
    target_link_libraries(aquascan_jni PRIVATE jnigraphics)
  endif()
  set_target_properties(aquascan_jni PROPERTIES CXX_VISIBILITY_PRESET hidden)
endif()

if(AQ_BUILD_TOOLS)
  add_executable(aqscan tools/aqscan.cpp tools/pnm.cpp)
  target_include_directories(aqscan PRIVATE tools)
  target_link_libraries(aqscan PRIVATE aquascan)
endif()

if(AQ_BUILD_TESTS)
  enable_testing()
  add_executable(aq_tests
    tests/main.cpp
    tests/synth.cpp
    tests/test_geometry.cpp
    tests/test_detect.cpp
    tests/test_filters.cpp
    tests/test_pdf.cpp
    tests/test_jpeg.cpp
    tests/test_capi.cpp
    tests/test_render.cpp
    tests/test_pagenet.cpp
  )
  target_include_directories(aq_tests PRIVATE src)
  target_link_libraries(aq_tests PRIVATE aquascan)
  add_test(NAME unit COMMAND aq_tests WORKING_DIRECTORY ${CMAKE_CURRENT_BINARY_DIR})
endif()
