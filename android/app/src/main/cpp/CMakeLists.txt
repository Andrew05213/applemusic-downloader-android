cmake_minimum_required(VERSION 3.22)
project(m0 C)
add_library(m0 SHARED probe.c)
target_compile_options(m0 PRIVATE -Wall -Wextra -Werror)
