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
project(KOcr LANGUAGES CXX)

# 使用 C++20 标准（关闭编译器私有扩展，保证 Windows / Linux 行为一致）
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Visual Studio (MSVC) 下按 UTF-8 读取源码，避免中文注释和输出报错
if(MSVC)
	add_compile_options(/utf-8)
endif()

# 第 1 步：最简入门程序（零第三方依赖）
add_executable(step01_hello step01_hello/main.cpp)
