cmake_minimum_required(VERSION 3.22.1)
project(riffley LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

# Engine core: plain C++, no Android or Oboe dependencies, so it can be
# unit-tested on a desktop machine (see native-tests/).
add_library(riffley_core STATIC
        core/EngineCore.cpp
        core/Metronome.cpp
        core/Track.cpp
        core/TakeCommit.cpp
        core/HumTake.cpp
        core/Synth.cpp
        core/Sampler.cpp
        core/Drums.cpp
        core/Effects.cpp
        core/Tuner.cpp
        core/HumAnalyzer.cpp
        core/ChordDetector.cpp
        core/WavFile.cpp)
target_include_directories(riffley_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(riffley_core PRIVATE -Wall -Wextra -O2)
# The hum analysis is heavy number crunching: let the compiler vectorise it.
set_source_files_properties(core/HumAnalyzer.cpp core/ChordDetector.cpp PROPERTIES COMPILE_OPTIONS "-O3;-ffast-math")

add_library(riffley SHARED
        OboeEngine.cpp
        jni_bridge.cpp)
target_link_libraries(riffley riffley_core oboe::oboe log android)
target_compile_options(riffley PRIVATE -Wall -Wextra -O2)
