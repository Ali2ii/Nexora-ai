cmake_minimum_required(VERSION 3.22.1)
project("nexora_native" LANGUAGES C CXX ASM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ------------------------------------------------------------------------------
# Force Release (-O3 -DNDEBUG) for ALL native targets even in Android Debug APKs.
# Android Gradle Plugin passes -DCMAKE_BUILD_TYPE=Debug and -O0 for Debug builds,
# which makes ggml/llama.cpp ~25-40x slower (e.g. 0.38 tok/s on Qwen3.5-4B).
# ------------------------------------------------------------------------------
set(CMAKE_BUILD_TYPE "Release" CACHE STRING "Build type forced to Release for native inference speed" FORCE)

foreach(_flag_var
    CMAKE_C_FLAGS
    CMAKE_CXX_FLAGS
    CMAKE_C_FLAGS_DEBUG
    CMAKE_CXX_FLAGS_DEBUG
    CMAKE_C_FLAGS_RELWITHDEBINFO
    CMAKE_CXX_FLAGS_RELWITHDEBINFO
    CMAKE_C_FLAGS_RELEASE
    CMAKE_CXX_FLAGS_RELEASE
)
    if(DEFINED ${_flag_var})
        string(REGEX REPLACE "(^|[ \t])-O[012gs]([ \t]|$)" "\\1\\2" ${_flag_var} "${${_flag_var}}")
        string(REGEX REPLACE "(^|[ \t])-fno-omit-frame-pointer([ \t]|$)" "\\1\\2" ${_flag_var} "${${_flag_var}}")
    endif()
endforeach()

set(NEXORA_PERF_FLAGS "-O3 -DNDEBUG -funroll-loops -fomit-frame-pointer")
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(NEXORA_PERF_FLAGS "${NEXORA_PERF_FLAGS} -march=armv8.2-a+fp16+dotprod+i8mm")
endif()

set(CMAKE_C_FLAGS_DEBUG "${CMAKE_C_FLAGS_DEBUG} ${NEXORA_PERF_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_DEBUG "${CMAKE_CXX_FLAGS_DEBUG} ${NEXORA_PERF_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS_RELEASE "${CMAKE_C_FLAGS_RELEASE} ${NEXORA_PERF_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} ${NEXORA_PERF_FLAGS}" CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} ${NEXORA_PERF_FLAGS}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${NEXORA_PERF_FLAGS}")

# ------------------------------------------------------------------------------
# 1. Hardware / Graphics / NNAPI Native Diagnostic Probe (libnexora_gpu_probe.so)
# ------------------------------------------------------------------------------
add_library(nexora_gpu_probe SHARED nexora_gpu_probe.cpp)
target_compile_features(nexora_gpu_probe PRIVATE cxx_std_17)
target_compile_options(nexora_gpu_probe PRIVATE -O3 -DNDEBUG)
target_link_libraries(nexora_gpu_probe PRIVATE log dl)

# ------------------------------------------------------------------------------
# 2. Real Native llama.cpp (ARM64 NEON/FP16/dotprod/i8mm CPU + Vulkan GPU)
#    Self-healing source resolution: uses local third_party/llama.cpp if complete,
#    otherwise fetches official ggml-org/llama.cpp tag b12931 into CMake's build
#    cache (.cxx/_deps/llama_src) so workspace file limits never truncate it.
# ------------------------------------------------------------------------------
set(LOCAL_LLAMA_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")
set(VULKAN_HPP_INC "${CMAKE_CURRENT_SOURCE_DIR}/third_party/vulkan-hpp/include")

if(EXISTS "${LOCAL_LLAMA_SRC_DIR}/CMakeLists.txt" AND EXISTS "${LOCAL_LLAMA_SRC_DIR}/ggml/src/ggml-version.h.in")
    set(LLAMA_SRC_DIR "${LOCAL_LLAMA_SRC_DIR}")
    message(STATUS "Nexora AI: Using bundled llama.cpp at ${LLAMA_SRC_DIR}")
else()
    set(_llama_cache_dir "${CMAKE_CURRENT_BINARY_DIR}/_deps")
    set(_llama_tarball "${_llama_cache_dir}/llama-cpp-b12931.tar.gz")
    set(_llama_extracted "${_llama_cache_dir}/llama.cpp-b12931")
    if(NOT EXISTS "${_llama_extracted}/ggml/src/ggml-version.h.in")
        file(MAKE_DIRECTORY "${_llama_cache_dir}")
        if(NOT EXISTS "${_llama_tarball}")
            message(STATUS "Nexora AI: Downloading ggml-org/llama.cpp b12931 into CMake build cache...")
            file(DOWNLOAD
                "https://github.com/ggml-org/llama.cpp/archive/refs/tags/b12931.tar.gz"
                "${_llama_tarball}"
                TLS_VERIFY ON
                STATUS _dl_status
            )
            list(GET _dl_status 0 _dl_code)
            if(NOT _dl_code EQUAL 0)
                file(REMOVE "${_llama_tarball}")
                message(FATAL_ERROR "Nexora AI: Failed to download llama.cpp b12931: ${_dl_status}")
            endif()
        endif()
        message(STATUS "Nexora AI: Extracting llama.cpp b12931...")
        file(ARCHIVE_EXTRACT INPUT "${_llama_tarball}" DESTINATION "${_llama_cache_dir}")
    endif()
    set(LLAMA_SRC_DIR "${_llama_extracted}")
    message(STATUS "Nexora AI: Using cached llama.cpp at ${LLAMA_SRC_DIR}")
endif()

if(EXISTS "${LLAMA_SRC_DIR}/CMakeLists.txt")
    # Build llama.cpp & ggml statically and link them into libnexora_llama.so
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
    set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
    set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
    set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
    set(LLAMA_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)

    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
    set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU ON CACHE BOOL "" FORCE)
    set(GGML_USE_CPU ON CACHE BOOL "" FORCE)
    set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
    set(GGML_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
    set(GGML_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)

    # Ensure zero Vulkan debug/validation overhead
    set(GGML_VULKAN_DEBUG OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN_VALIDATE OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN_CHECK_RESULTS OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN_MEMORY_DEBUG OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN_PERF OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN_SHADER_DEBUG_INFO OFF CACHE BOOL "" FORCE)

    # Target POCO X6 Pro (Dimensity 8300 Ultra ARMv9 Cortex-A715/A510: NEON + FP16 + dotprod + i8mm)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_CPU_ARM_ARCH "armv8.2-a+fp16+dotprod+i8mm" CACHE STRING "" FORCE)
    endif()

    # Configure Vulkan GPU backend (-DGGML_VULKAN=ON) using Android NDK Vulkan loader,
    # NDK bundled glslc shader compiler, NDK bundled SPIRV-Headers, and local Vulkan-Hpp headers.
    set(NEXORA_VULKAN_ENABLED OFF)
    if(ANDROID AND EXISTS "${VULKAN_HPP_INC}/vulkan/vulkan.hpp")
        find_program(NEXORA_GLSLC
            NAMES glslc glslc.exe
            HINTS
                "${ANDROID_NDK}/shader-tools/linux-x86_64"
                "${ANDROID_NDK}/shader-tools/darwin-x86_64"
                "${ANDROID_NDK}/shader-tools/windows-x86_64"
            NO_CMAKE_FIND_ROOT_PATH
        )
        find_library(NEXORA_VULKAN_LIB_DEFAULT vulkan)
        set(NEXORA_VULKAN_LIB "${NEXORA_VULKAN_LIB_DEFAULT}")
        if(NEXORA_VULKAN_LIB_DEFAULT)
            # NDK API 24 stub only exports Vulkan 1.0; resolve API 29+ stub for Vulkan 1.1+
            # entrypoints (e.g. vkGetPhysicalDeviceFeatures2) while keeping minSdk = 24.
            get_filename_component(_vk_api_dir "${NEXORA_VULKAN_LIB_DEFAULT}" DIRECTORY)
            get_filename_component(_vk_arch_dir "${_vk_api_dir}" DIRECTORY)
            foreach(_vk_api IN ITEMS 29 30 33 34 35)
                if(EXISTS "${_vk_arch_dir}/${_vk_api}/libvulkan.so")
                    set(NEXORA_VULKAN_LIB "${_vk_arch_dir}/${_vk_api}/libvulkan.so")
                    break()
                endif()
            endforeach()
        endif()
        set(_ndk_spirv_inc "${ANDROID_NDK}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
        if(NEXORA_GLSLC AND NEXORA_VULKAN_LIB AND EXISTS "${_ndk_spirv_inc}/spirv/unified1/spirv.hpp")
            set(Vulkan_GLSLC_EXECUTABLE "${NEXORA_GLSLC}" CACHE FILEPATH "" FORCE)
            set(Vulkan_INCLUDE_DIR "${VULKAN_HPP_INC}" CACHE PATH "" FORCE)
            set(Vulkan_LIBRARY "${NEXORA_VULKAN_LIB}" CACHE FILEPATH "" FORCE)
            set(SPIRV-Headers_DIR "${CMAKE_CURRENT_SOURCE_DIR}/cmake" CACHE PATH "" FORCE)
            set(GGML_VULKAN_SPIRV_INCLUDE_DIR "${_ndk_spirv_inc}" CACHE PATH "" FORCE)

            # Generate host toolchain for vulkan-shaders-gen that explicitly forwards CMAKE_MAKE_PROGRAM (Android SDK Ninja)
            find_program(NEXORA_HOST_CC NAMES gcc clang cc NO_CMAKE_FIND_ROOT_PATH)
            find_program(NEXORA_HOST_CXX NAMES g++ clang++ c++ NO_CMAKE_FIND_ROOT_PATH)
            if(NEXORA_HOST_CC AND NEXORA_HOST_CXX)
                set(_nexora_host_tc "${CMAKE_CURRENT_BINARY_DIR}/nexora-host-toolchain.cmake")
                file(WRITE "${_nexora_host_tc}"
                    "set(CMAKE_SYSTEM_NAME \"${CMAKE_HOST_SYSTEM_NAME}\")\n"
                    "set(CMAKE_C_COMPILER \"${NEXORA_HOST_CC}\")\n"
                    "set(CMAKE_CXX_COMPILER \"${NEXORA_HOST_CXX}\")\n"
                    "set(CMAKE_MAKE_PROGRAM \"${CMAKE_MAKE_PROGRAM}\" CACHE FILEPATH \"\" FORCE)\n"
                )
                set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${_nexora_host_tc}" CACHE FILEPATH "" FORCE)

                # Patch ggml-vulkan/CMakeLists.txt so ExternalProject_Add forwards CMAKE_MAKE_PROGRAM
                # directly to the host Ninja generator (required under Android SDK CMake).
                set(_ggml_vk_cmake "${LLAMA_SRC_DIR}/ggml/src/ggml-vulkan/CMakeLists.txt")
                if(EXISTS "${_ggml_vk_cmake}")
                    file(READ "${_ggml_vk_cmake}" _vk_cmake_content)
                    if(NOT _vk_cmake_content MATCHES "CMAKE_MAKE_PROGRAM")
                        string(REPLACE
                            "-DCMAKE_INSTALL_BINDIR=."
                            "-DCMAKE_INSTALL_BINDIR=.\n                   -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
                            _vk_cmake_patched
                            "${_vk_cmake_content}"
                        )
                        file(WRITE "${_ggml_vk_cmake}" "${_vk_cmake_patched}")
                        message(STATUS "Nexora AI: Patched ggml-vulkan ExternalProject_Add with CMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}")
                    endif()
                endif()
            endif()

            set(GGML_VULKAN ON CACHE BOOL "" FORCE)
            set(NEXORA_VULKAN_ENABLED ON)
            include_directories(SYSTEM "${VULKAN_HPP_INC}")
            message(STATUS "Nexora AI: Enabling ggml-vulkan (-DGGML_VULKAN=ON) with glslc=${NEXORA_GLSLC}, lib=${NEXORA_VULKAN_LIB}")
        else()
            set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
            message(WARNING "Nexora AI: NDK glslc, libvulkan.so, or SPIRV-Headers not found; building llama.cpp CPU-only")
        endif()
    else()
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    endif()

    add_subdirectory("${LLAMA_SRC_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_build" EXCLUDE_FROM_ALL)

    add_library(nexora_llama SHARED nexora_llama_jni.cpp)
    target_compile_features(nexora_llama PRIVATE cxx_std_17)
    target_include_directories(nexora_llama PRIVATE
        "${LLAMA_SRC_DIR}/include"
        "${LLAMA_SRC_DIR}/ggml/include"
    )
    if(NEXORA_VULKAN_ENABLED)
        target_compile_definitions(nexora_llama PRIVATE NEXORA_HAS_VULKAN=1)
    else()
        target_compile_definitions(nexora_llama PRIVATE NEXORA_HAS_VULKAN=0)
    endif()

    # Explicitly enforce -O3, -DNDEBUG, GGML_USE_CPU=1, and ARMv8.2-A FP16+dotprod+i8mm
    # on every ggml / llama / JNI target so Debug APKs never fall back to -O0.
    foreach(_opt_target ggml-base ggml-cpu ggml-vulkan ggml llama nexora_llama)
        if(TARGET ${_opt_target})
            target_compile_options(${_opt_target} PRIVATE
                $<$<COMPILE_LANGUAGE:C,CXX>:-O3>
                $<$<COMPILE_LANGUAGE:C,CXX>:-DNDEBUG>
                $<$<COMPILE_LANGUAGE:C,CXX>:-funroll-loops>
                $<$<COMPILE_LANGUAGE:C,CXX>:-fomit-frame-pointer>
                $<$<AND:$<STREQUAL:${ANDROID_ABI},arm64-v8a>,$<COMPILE_LANGUAGE:C,CXX>>:-march=armv8.2-a+fp16+dotprod+i8mm>
            )
            target_compile_definitions(${_opt_target} PRIVATE NDEBUG GGML_USE_CPU=1)
        endif()
    endforeach()

    target_link_libraries(nexora_llama PRIVATE
        llama
        ggml
        log
        android
        dl
    )
endif()
