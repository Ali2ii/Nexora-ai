# Minimal CMake package config redirecting SPIRV-Headers::SPIRV-Headers
# to the SPIRV-Headers already bundled inside the Android NDK (shaderc).
if(NOT TARGET SPIRV-Headers::SPIRV-Headers)
    set(_ndk_spirv_inc "${ANDROID_NDK}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
    if(NOT EXISTS "${_ndk_spirv_inc}/spirv/unified1/spirv.hpp")
        message(FATAL_ERROR "Android NDK bundled SPIRV-Headers not found at ${_ndk_spirv_inc}")
    endif()
    add_library(SPIRV-Headers::SPIRV-Headers INTERFACE IMPORTED)
    set_target_properties(SPIRV-Headers::SPIRV-Headers PROPERTIES
        INTERFACE_INCLUDE_DIRECTORIES "${_ndk_spirv_inc}"
    )
endif()
set(SPIRV-Headers_FOUND TRUE)
