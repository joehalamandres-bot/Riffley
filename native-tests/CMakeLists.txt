# Desktop unit tests for the engine core (no Android needed):
#   cmake -S native-tests -B native-tests/build && cmake --build native-tests/build && native-tests/build/engine_tests
cmake_minimum_required(VERSION 3.16)
project(riffley_native_tests LANGUAGES CXX)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(SRC ${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp)
add_executable(engine_tests
        engine_tests.cpp
        chord_tests.cpp
        ${SRC}/core/EngineCore.cpp
        ${SRC}/core/Metronome.cpp
        ${SRC}/core/Track.cpp
        ${SRC}/core/Synth.cpp
        ${SRC}/core/Sampler.cpp
        ${SRC}/core/Drums.cpp
        ${SRC}/core/Effects.cpp
        ${SRC}/core/Tuner.cpp
        ${SRC}/core/HumAnalyzer.cpp
        ${SRC}/core/ChordDetector.cpp
        ${SRC}/core/WavFile.cpp)
target_include_directories(engine_tests PRIVATE ${SRC})
target_compile_options(engine_tests PRIVATE -Wall -Wextra -Werror)
find_package(Threads REQUIRED)
target_link_libraries(engine_tests Threads::Threads)

# Command-line chord detector for the benchmarks in tools/chords.
add_executable(chord_bench
        chord_bench.cpp
        ${SRC}/core/ChordDetector.cpp
        ${SRC}/core/WavFile.cpp)
target_include_directories(chord_bench PRIVATE ${SRC})
target_compile_options(chord_bench PRIVATE -Wall -Wextra -Werror)
