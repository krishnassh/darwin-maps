cmake_minimum_required(VERSION 3.22)
project(darwinmap CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_program(GLSLC glslc HINTS "${ANDROID_NDK}/shader-tools/${ANDROID_HOST_TAG}" REQUIRED NO_CMAKE_FIND_ROOT_PATH)
file(GLOB COMMON "${CMAKE_CURRENT_SOURCE_DIR}/shaders/*.glsl")
set(MADE "${CMAKE_CURRENT_BINARY_DIR}/shaders")
file(MAKE_DIRECTORY "${MADE}")
foreach(SHADER area.vert area.frag line.vert line.frag once.frag image.vert image.frag sprite.vert sprite.frag)
    add_custom_command(
        OUTPUT "${MADE}/${SHADER}.inc"
        COMMAND "${GLSLC}" --target-env=vulkan1.0 -O -mfmt=num -o "${MADE}/${SHADER}.inc" "${CMAKE_CURRENT_SOURCE_DIR}/shaders/${SHADER}"
        DEPENDS "shaders/${SHADER}" ${COMMON})
    list(APPEND SHADERS "${MADE}/${SHADER}.inc")
endforeach()

add_library(darwinmap SHARED bridge.cpp camera.cpp gpu.cpp map.cpp names.cpp tile.cpp ${SHADERS})
target_include_directories(darwinmap PRIVATE "${MADE}")
target_compile_options(darwinmap PRIVATE -O3 -Wall -Wextra -fno-rtti -fno-exceptions -fvisibility=hidden -ffunction-sections)
target_link_options(darwinmap PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(darwinmap vulkan android)
