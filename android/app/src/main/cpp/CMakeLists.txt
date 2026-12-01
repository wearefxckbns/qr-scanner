cmake_minimum_required(VERSION 3.22.1)
project(qr_jni)

add_library(qr_core SHARED IMPORTED)
set_target_properties(qr_core PROPERTIES
    IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libqr_core.so)

add_library(qr_jni SHARED qr_jni.cpp)

target_include_directories(qr_jni PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../rust/qr-core)
target_link_libraries(qr_jni qr_core log)
