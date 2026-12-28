#
# Copyright (c) 2022-2026 KCloud-Platform-IoT Author or Authors. All Rights Reserved.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

cmake_minimum_required(VERSION 3.20)
project(KOCR LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)          # 用 C++20
set(CMAKE_CXX_STANDARD_REQUIRED ON) # 必须是 C++20，不支持就报错
set(CMAKE_CXX_EXTENSIONS OFF)       # 严格标准模式，不用编译器扩展

add_executable(ocr src/main.cpp)

# 增加OpenCV依赖
find_package(OpenCV REQUIRED)
find_package(Threads REQUIRED)
# 根据 OpenCV 的头文件目录搜索 #include <opencv2/opencv.hpp>
target_include_directories(ocr PRIVATE ${OpenCV_INCLUDE_DIRS})
# 链接 OpenCV 的库文件（.so）
target_link_libraries(ocr PRIVATE ${OpenCV_LIBS} Threads::Threads)
