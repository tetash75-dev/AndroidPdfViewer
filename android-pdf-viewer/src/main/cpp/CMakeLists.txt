cmake_minimum_required(VERSION 3.22.1)
project(pdfviewerext C)

add_library(pdfviewerext SHARED pdfviewer_ext.c)
target_link_libraries(pdfviewerext dl log)
# 16 KB page size support
target_link_options(pdfviewerext PRIVATE "-Wl,-z,max-page-size=16384")
