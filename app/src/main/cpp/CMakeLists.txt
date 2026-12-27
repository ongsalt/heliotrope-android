cmake_minimum_required(VERSION 3.22.1)
project(haruka_vulkan LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_program(GLSLC_EXE glslc
  HINTS "${CMAKE_ANDROID_NDK}/shader-tools/linux-x86_64"
        "/home/ongsalt/Android/Sdk/ndk/27.0.12077973/shader-tools/linux-x86_64"
  REQUIRED)

find_program(SPIRV_VAL_EXE spirv-val
  HINTS "${CMAKE_ANDROID_NDK}/shader-tools/linux-x86_64"
        "/home/ongsalt/Android/Sdk/ndk/27.0.12077973/shader-tools/linux-x86_64")

set(SHADER_GEN_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated_shaders")
file(MAKE_DIRECTORY "${SHADER_GEN_DIR}")

function(add_spv_shader NAME ARRAY_NAME)
  set(SRC "${CMAKE_CURRENT_SOURCE_DIR}/shaders/${NAME}.comp")
  set(SPV "${SHADER_GEN_DIR}/${NAME}.spv")
  set(HDR "${SHADER_GEN_DIR}/${NAME}.spv.h")
  if(SPIRV_VAL_EXE)
    add_custom_command(
      OUTPUT "${HDR}"
      COMMAND "${GLSLC_EXE}" --target-env=vulkan1.3 -O "${SRC}" -o "${SPV}"
      COMMAND "${SPIRV_VAL_EXE}" --target-env vulkan1.3 "${SPV}"
      COMMAND "${CMAKE_COMMAND}" -DINPUT="${SPV}" -DOUTPUT="${HDR}" -DARRAY_NAME="${ARRAY_NAME}"
              -P "${CMAKE_CURRENT_SOURCE_DIR}/embed_spv.cmake"
      DEPENDS "${SRC}" "${CMAKE_CURRENT_SOURCE_DIR}/embed_spv.cmake"
      COMMENT "Compiling and validating ${NAME}.comp"
    )
  else()
    add_custom_command(
      OUTPUT "${HDR}"
      COMMAND "${GLSLC_EXE}" --target-env=vulkan1.3 -O "${SRC}" -o "${SPV}"
      COMMAND "${CMAKE_COMMAND}" -DINPUT="${SPV}" -DOUTPUT="${HDR}" -DARRAY_NAME="${ARRAY_NAME}"
              -P "${CMAKE_CURRENT_SOURCE_DIR}/embed_spv.cmake"
      DEPENDS "${SRC}" "${CMAKE_CURRENT_SOURCE_DIR}/embed_spv.cmake"
      COMMENT "Compiling ${NAME}.comp"
    )
  endif()
  set(ALL_SHADER_HDRS ${ALL_SHADER_HDRS} "${HDR}" PARENT_SCOPE)
endfunction()

set(ALL_SHADER_HDRS "")
add_spv_shader(dequant kDequantSpv)
add_spv_shader(matmul kMatmulSpv)
add_spv_shader(attention kAttentionSpv)
add_spv_shader(layernorm kLayernormSpv)
add_spv_shader(swiglu_norm kSwigluNormSpv)
add_spv_shader(slot_logits kSlotLogitsSpv)
add_spv_shader(slot_gather kSlotGatherSpv)
add_spv_shader(pool_mid kPoolMidSpv)
add_spv_shader(pool_tail kPoolTailSpv)
add_spv_shader(head_gemv kHeadGemvSpv)
add_spv_shader(bicubic kBicubicSpv)

option(HARUKA_BUILD_CLI "Build standalone haruka_cli executable" ON)

add_library(haruka_core STATIC
  json_min.cpp
  safetensors.cpp
  bicubic.cpp
  vk_context.cpp
  haruka_engine.cpp
  ${ALL_SHADER_HDRS}
)
target_include_directories(haruka_core PUBLIC
  "${CMAKE_CURRENT_SOURCE_DIR}"
  "${SHADER_GEN_DIR}"
)
target_compile_options(haruka_core PRIVATE -O3 -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(haruka_core PUBLIC vulkan z)

if(ANDROID)
  add_library(haruka_vulkan SHARED jni_bridge.cpp)
  target_compile_options(haruka_vulkan PRIVATE -O3 -Wall -Wextra -Wno-unused-parameter)
  target_link_options(haruka_vulkan PRIVATE "-Wl,-z,max-page-size=16384")
  target_link_libraries(haruka_vulkan PRIVATE haruka_core android log jnigraphics)
endif()

if(HARUKA_BUILD_CLI)
  add_executable(haruka_cli haruka_cli.cpp)
  target_link_libraries(haruka_cli PRIVATE haruka_core)
endif()
