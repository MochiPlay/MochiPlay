cmake_minimum_required(VERSION 3.15)
project(MochiSmtc LANGUAGES CXX)

add_library(MochiSmtc SHARED Smtc.cpp)
target_compile_features(MochiSmtc PRIVATE cxx_std_20)
target_compile_options(MochiSmtc PRIVATE /permissive- /EHsc /utf-8)
target_link_libraries(MochiSmtc PRIVATE windowsapp shcore shlwapi)
set_target_properties(MochiSmtc PROPERTIES MSVC_RUNTIME_LIBRARY MultiThreaded)
