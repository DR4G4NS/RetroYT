cmake_minimum_required(VERSION 3.22.1)
project(retroyt_lame C)

# Build the upstream encoder from source for each Android ABI. No decoder or
# proprietary binaries are linked; Android MediaCodec supplies decoded PCM.
set(LAME_SOURCES VbrTag.c bitstream.c encoder.c fft.c gain_analysis.c id3tag.c
    lame.c newmdct.c presets.c psymodel.c quantize.c quantize_pvt.c reservoir.c
    set_get.c tables.c takehiro.c util.c vbrquantize.c version.c mpglib_interface.c)
list(TRANSFORM LAME_SOURCES PREPEND "lame/libmp3lame/")
add_library(retroyt_lame SHARED native_lame.c ${LAME_SOURCES})
target_include_directories(retroyt_lame PRIVATE . lame/include lame/libmp3lame
    lame/libmp3lame/vector)
target_compile_definitions(retroyt_lame PRIVATE HAVE_CONFIG_H=1)
# Keep the upstream quality algorithms and IEEE arithmetic. In particular,
# -ffast-math is deliberately absent, even in release builds.
target_compile_options(retroyt_lame PRIVATE -O3 -fvisibility=hidden)
target_link_options(retroyt_lame PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(retroyt_lame m)

# Shine is an explicit faster conversion option. LAME remains the fidelity
# default. Both engines are built locally, never extracted from another app.
set(SHINE_SOURCES bitstream.c huffman.c l3bitstream.c l3loop.c l3mdct.c
    l3subband.c layer3.c reservoir.c tables.c)
list(TRANSFORM SHINE_SOURCES PREPEND "shine/")
add_library(retroyt_shine SHARED native_shine.c ${SHINE_SOURCES})
target_include_directories(retroyt_shine PRIVATE shine)
# The upstream fixed-point arithmetic requires signed wrapping semantics.
target_compile_options(retroyt_shine PRIVATE -O3 -fwrapv -fsigned-char -fvisibility=hidden)
target_link_options(retroyt_shine PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(retroyt_shine m)
