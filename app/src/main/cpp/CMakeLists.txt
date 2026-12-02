cmake_minimum_required(VERSION 3.22.1)
project("nexora_gpu_probe" LANGUAGES CXX)

add_library(nexora_gpu_probe SHARED nexora_gpu_probe.cpp)

target_compile_features(nexora_gpu_probe PRIVATE cxx_std_17)
target_link_libraries(nexora_gpu_probe log dl)
