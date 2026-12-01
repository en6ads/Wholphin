cmake_minimum_required(VERSION 3.18)
project(wholphinmvc3d LANGUAGES C)
# Blu-ray 3D (MVC) player for the Fire TV Cube 3, with the Fire TV AV module's MVC 3D helper.
# libmvc3dplay/: the hardware path of djnice's libmvc3dplay (see README.md), unchanged.
add_library(wholphinmvc3d SHARED
    wholphinmvc3d.c
    mvc3d_player.c
    libmvc3dplay/src/mvc3dhw.c
    libmvc3dplay/src/mvcfnr.c)
target_include_directories(wholphinmvc3d PRIVATE include libmvc3dplay/include)
target_compile_options(wholphinmvc3d PRIVATE -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(wholphinmvc3d PRIVATE log dl m)
target_link_options(wholphinmvc3d PRIVATE -Wl,-z,max-page-size=16384)
