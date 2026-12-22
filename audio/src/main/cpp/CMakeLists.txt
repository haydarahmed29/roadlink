cmake_minimum_required(VERSION 3.18)
project(roadlink_opus C)

set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
# Not fixed point: its ARM routines are assembly files that Opus' own CMake script does not build.
set(OPUS_FIXED_POINT OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/opus-1.4 opus EXCLUDE_FROM_ALL)

add_library(roadlinkopus SHARED opus_jni.c)
target_link_libraries(roadlinkopus PRIVATE opus)
if(ANDROID)
    # Android 15+ devices may use 16 KB memory pages.
    target_link_options(roadlinkopus PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
else()
    find_package(JNI REQUIRED)
    target_include_directories(roadlinkopus PRIVATE ${JNI_INCLUDE_DIRS})
endif()
