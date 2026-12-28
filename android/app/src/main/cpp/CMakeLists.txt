cmake_minimum_required(VERSION 3.22.1)
project(opensleep_sharedfiles C)

add_library(opensleep_sharedfiles SHARED shared_files.c)
# The library defines libc's own names (open, fopen, stat ...): no fortified inline versions of them here.
target_compile_options(opensleep_sharedfiles PRIVATE -Wall -Wextra -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 -fno-builtin)
# DF_1_GLOBAL: the dynamic linker looks names up in this library first for every library loaded after it.
target_link_options(opensleep_sharedfiles PRIVATE -Wl,-z,global -Wl,-z,max-page-size=16384)
target_link_libraries(opensleep_sharedfiles PRIVATE dl log)
