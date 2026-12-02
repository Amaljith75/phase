cmake_minimum_required(VERSION 3.22.1)
project(phase_audio C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

# Portable engine core — no Android dependencies (also built by engine-tests
# on the host and intended for reuse behind an iOS CoreAudio host).
add_library(phase_engine STATIC
    engine/StemEngine.cpp
    engine/PcmSource.cpp
    engine/Recorder.cpp
    engine/AudioWriters.cpp
    engine/Exporter.cpp
    engine/Mastering.cpp
    engine/Mp3Writer.cpp)
target_include_directories(phase_engine PUBLIC engine)

# LAME MP3 encoder (LGPL): unmodified 3.100 source, built as its own shared
# library and linked dynamically, so it can be replaced independently.
set(LAME_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/lame-3.100)
file(GLOB LAME_SOURCES ${LAME_DIR}/libmp3lame/*.c)
add_library(mp3lame SHARED ${LAME_SOURCES})
target_include_directories(mp3lame PUBLIC ${LAME_DIR}/include PRIVATE ${LAME_DIR}/libmp3lame)
target_compile_definitions(mp3lame PRIVATE STDC_HEADERS HAVE_STDINT_H HAVE_INTTYPES_H HAVE_LIMITS_H ieee754_float32_t=float)
target_compile_options(mp3lame PRIVATE -O2 -w)
target_link_libraries(mp3lame m)
target_compile_definitions(phase_engine PUBLIC PHASE_WITH_LAME)
target_link_libraries(phase_engine mp3lame)

# Android host: Oboe output stream + JNI bridge.
add_library(phaseaudio SHARED
    android/OboeHost.cpp
    android/jni_bridge.cpp)
target_link_libraries(phaseaudio phase_engine oboe::oboe log android)
# Strip symbols and hide internals: smaller, harder to reverse-engineer.
target_compile_options(phase_engine PRIVATE -fvisibility=hidden -fvisibility-inlines-hidden)
target_compile_options(phaseaudio PRIVATE -fvisibility=hidden -fvisibility-inlines-hidden)
target_link_options(phaseaudio PRIVATE -Wl,--gc-sections -s)
