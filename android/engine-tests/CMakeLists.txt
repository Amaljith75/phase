cmake_minimum_required(VERSION 3.18)
project(phase_engine_tests CXX C)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

set(CPP ${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp)

add_executable(engine_test
  engine_test.cpp
  ${CPP}/engine/StemEngine.cpp
  ${CPP}/engine/PcmSource.cpp
  ${CPP}/engine/Recorder.cpp
  ${CPP}/engine/AudioWriters.cpp
  ${CPP}/engine/Exporter.cpp
  ${CPP}/engine/Mastering.cpp
  ${CPP}/engine/Mp3Writer.cpp)
target_include_directories(engine_test PRIVATE ${CPP}/engine)

set(LAME_DIR ${CPP}/third_party/lame-3.100)
file(GLOB LAME_SOURCES ${LAME_DIR}/libmp3lame/*.c)
add_library(mp3lame SHARED ${LAME_SOURCES})
target_include_directories(mp3lame PUBLIC ${LAME_DIR}/include PRIVATE ${LAME_DIR}/libmp3lame)
target_compile_definitions(mp3lame PRIVATE STDC_HEADERS HAVE_STDINT_H HAVE_INTTYPES_H HAVE_LIMITS_H ieee754_float32_t=float)
target_compile_options(mp3lame PRIVATE -O2 -w)
target_link_libraries(mp3lame m)
target_compile_definitions(engine_test PRIVATE PHASE_WITH_LAME)
target_link_libraries(engine_test mp3lame)
target_compile_options(engine_test PRIVATE -Wall -Wextra -O2)
target_link_libraries(engine_test pthread m)
