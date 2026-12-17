#!/bin/sh
# Rebuild ISO226Loudness.exe on Linux/WSL with mingw-w64 (no Visual Studio needed).
set -e
CXX=x86_64-w64-mingw32-g++
x86_64-w64-mingw32-gcc -std=c11 -O2 -c pc_vocal.c -o /tmp/pc_vocal.o
$CXX -std=c++17 -O2 -shared -static -DUNICODE -D_UNICODE -Isdk_shim -I. iso226_apo.cpp /tmp/pc_vocal.o iso226_apo.def -o iso226_apo.dll -ladvapi32 -lole32 -luuid
x86_64-w64-mingw32-windres -O coff iso226_setup.rc -o /tmp/setup_res.o
$CXX -std=c++17 -O2 -mwindows -municode -static -I. iso226_setup.cpp /tmp/setup_res.o -o ISO226Loudness.exe -lcomctl32 -ladvapi32 -lgdi32 -luser32 -lshell32 -lole32 -luuid
echo built ISO226Loudness.exe
