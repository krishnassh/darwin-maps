cmake_minimum_required(VERSION 3.22)
project(darwinmap CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_program(GLSLC glslc HINTS "${ANDROID_NDK}/shader-tools/${ANDROID_HOST_TAG}" REQUIRED NO_CMAKE_FIND_ROOT_PATH)
file(GLOB COMMON "${CMAKE_CURRENT_SOURCE_DIR}/shaders/*.glsl")
set(MADE "${CMAKE_CURRENT_BINARY_DIR}/shaders")
file(MAKE_DIRECTORY "${MADE}")
foreach(SHADER area.vert area.frag wall.vert wall.frag line.vert line.frag once.frag image.vert image.frag sprite.vert sprite.frag)
    add_custom_command(
        OUTPUT "${MADE}/${SHADER}.inc"
        COMMAND "${GLSLC}" --target-env=vulkan1.0 -Werror -O -mfmt=num -o "${MADE}/${SHADER}.inc" "${CMAKE_CURRENT_SOURCE_DIR}/shaders/${SHADER}"
        DEPENDS "shaders/${SHADER}" ${COMMON})
    list(APPEND SHADERS "${MADE}/${SHADER}.inc")
endforeach()

add_library(darwinmap SHARED bridge.cpp camera.cpp gpu.cpp map.cpp names.cpp tile.cpp
    apple/bldg142.cpp apple/style.cpp apple/vertex_pool.cpp apple/vmp4.cpp ${SHADERS})
# Apple's formats are read with exceptions, which stop at tile.cpp. The readers are ported code, not held to our warnings.
set_source_files_properties(tile.cpp PROPERTIES COMPILE_OPTIONS "-fexceptions")
set_source_files_properties(apple/bldg142.cpp apple/style.cpp apple/vertex_pool.cpp apple/vmp4.cpp
    PROPERTIES COMPILE_OPTIONS "-fexceptions;-w")
target_include_directories(darwinmap PRIVATE "${MADE}")
# Sign conversions are left out: Vulkan and JNI mix signed and unsigned sizes everywhere.
target_compile_options(darwinmap PRIVATE -O3 -fno-rtti -fno-exceptions -fvisibility=hidden -ffunction-sections
    -Wall -Wextra -Wpedantic -Wshadow -Wconversion -Wno-sign-conversion -Wimplicit-fallthrough -Werror)
target_link_options(darwinmap PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
# The "android" library is not there in a build for this computer: see tools/preview.
target_link_libraries(darwinmap vulkan z $<$<BOOL:${ANDROID}>:android>)
