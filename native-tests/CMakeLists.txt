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
        ${SRC}/core/TakeCommit.cpp
        ${SRC}/core/HumTake.cpp
        ${SRC}/core/Synth.cpp
        ${SRC}/core/Sampler.cpp
        ${SRC}/core/Drums.cpp
        ${SRC}/core/Effects.cpp
        ${SRC}/core/Tuner.cpp
        ${SRC}/core/HumAnalyzer.cpp
        ${SRC}/core/ChordDetector.cpp
        ${SRC}/core/WavFile.cpp)
target_include_directories(engine_tests PRIVATE ${SRC})
# Test-only seams in the engine (EngineCore.h); never defined for the app.
target_compile_definitions(engine_tests PRIVATE RIFFLEY_TEST_HOOKS)
target_compile_options(engine_tests PRIVATE -Wall -Wextra -Werror)
find_package(Threads REQUIRED)
target_link_libraries(engine_tests Threads::Threads)

# -DRIFFLEY_SANITIZE=ON: AddressSanitizer + UndefinedBehaviorSanitizer, so a
# test fails on memory written out of bounds or freed too early, which a normal
# build may get away with silently (CI runs both).
option(RIFFLEY_SANITIZE "Build engine_tests with ASan and UBSan" OFF)
if(RIFFLEY_SANITIZE)
  set(RIFFLEY_SAN_FLAGS -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer)
  target_compile_options(engine_tests PRIVATE ${RIFFLEY_SAN_FLAGS})
  target_link_options(engine_tests PRIVATE ${RIFFLEY_SAN_FLAGS})
endif()

# Command-line chord detector for the benchmarks in tools/chords.
add_executable(chord_bench
        chord_bench.cpp
        ${SRC}/core/ChordDetector.cpp
        ${SRC}/core/WavFile.cpp)
target_include_directories(chord_bench PRIVATE ${SRC})
target_compile_options(chord_bench PRIVATE -Wall -Wextra -Werror)
