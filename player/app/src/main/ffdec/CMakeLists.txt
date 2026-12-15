cmake_minimum_required(VERSION 3.18)
project(iso226player C)
# The Headphone Virtualiser's engine (libhpvirt.so), shared with that app.
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../../headphones/app/src/main/cpp hpvirt)
# FFmpeg decoding (libffdec.so), against static FFmpeg built by player/scripts/build_ffmpeg_android.sh.
set(FF ${CMAKE_CURRENT_SOURCE_DIR}/../../../../ffmpeg/${ANDROID_ABI})
add_library(ffdec SHARED ffdec.c ffdec_jni.c)
target_include_directories(ffdec PRIVATE ${FF}/include)
target_link_libraries(ffdec ${FF}/lib/libavformat.a ${FF}/lib/libavcodec.a ${FF}/lib/libswresample.a ${FF}/lib/libavutil.a z m log)
target_link_options(ffdec PRIVATE -Wl,-Bsymbolic -Wl,--exclude-libs,ALL)
