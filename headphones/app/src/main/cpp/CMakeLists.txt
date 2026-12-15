cmake_minimum_required(VERSION 3.18)
project(hpvirt C)
# pc_loudness.c is Surround Bridge's core/pc_loudness.c, unchanged (pc_types_hp.h stands in for bridge.h).
add_library(hpvirt SHARED hp_jni.c hp_virt.c pc_loudness.c)
target_link_libraries(hpvirt m log)
