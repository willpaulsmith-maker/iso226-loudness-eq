cmake_minimum_required(VERSION 3.18)
project(hpvirt C)
# pc_loudness.c is Surround Bridge's core/pc_loudness.c, unchanged (pc_types_hp.h stands in for bridge.h).
add_library(hpvirt SHARED hp_jni.c hp_virt.c hp_brir.c pc_loudness.c pc_vocal.c hp_drift.c hp_upmix.c)
# the BRIR convolution's inner loop: let the compiler vectorise it (NEON)
set_source_files_properties(hp_brir.c PROPERTIES COMPILE_OPTIONS "-O3;-fno-math-errno")
target_link_libraries(hpvirt m log)
