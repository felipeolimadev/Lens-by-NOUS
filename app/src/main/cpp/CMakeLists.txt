cmake_minimum_required(VERSION 3.22.1)
project(nous_hdrplus LANGUAGES CXX)

add_library(nous_hdrplus SHARED
    hdrplus/hdrplus_pipeline.cpp
    hdrplus/raw_burst_merge.cpp
)
target_compile_features(nous_hdrplus PRIVATE cxx_std_20)
target_compile_options(nous_hdrplus PRIVATE -O3 -Wall -Wextra -Werror)
find_library(android_log log)
target_link_libraries(nous_hdrplus PRIVATE ${android_log})
