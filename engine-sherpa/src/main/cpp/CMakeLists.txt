cmake_minimum_required(VERSION 3.22.1)
project(listening_whisper LANGUAGES CXX)

add_library(listening_whisper SHARED listening_whisper.cpp)
target_compile_features(listening_whisper PRIVATE cxx_std_17)
target_compile_options(listening_whisper PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_libraries(listening_whisper PRIVATE dl)
