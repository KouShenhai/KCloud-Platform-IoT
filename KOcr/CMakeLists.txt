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

# 第 2 步：实时画面预览与截图（需要 OpenCV；未安装时自动跳过，不影响第 1 步）
if(WIN32)
	find_package(OpenCV QUIET PATHS "D:/opencv/build" "C:/opencv/build")
else()
	find_package(OpenCV QUIET)
endif()

if(OpenCV_FOUND)
	message(STATUS "已找到 OpenCV ${OpenCV_VERSION} (${OpenCV_DIR})")
	add_executable(step02_capture step02_capture/main.cpp)
	target_include_directories(step02_capture PRIVATE ${OpenCV_INCLUDE_DIRS})
	target_link_libraries(step02_capture PRIVATE ${OpenCV_LIBS})
	if(WIN32)
		# 抓取本机屏幕（screen 模式）需要 Windows GDI / User32
		target_link_libraries(step02_capture PRIVATE gdi32 user32)
	endif()
else()
	message(STATUS "未检测到 OpenCV，已跳过 step02_capture（安装后重新加载 CMake 即可）")
endif()

# 第 3 步：识别单张图片中的英文和数字（需要 OpenCV + Tesseract；未安装时自动跳过）
find_package(Tesseract CONFIG QUIET)
set(KOCR_TESSERACT_TARGET "")
if(Tesseract_FOUND)
	if(TARGET Tesseract::libtesseract)
		set(KOCR_TESSERACT_TARGET Tesseract::libtesseract)
	elseif(TARGET libtesseract)
		set(KOCR_TESSERACT_TARGET libtesseract)
	endif()
elseif(UNIX)
	find_package(PkgConfig QUIET)
	if(PkgConfig_FOUND)
		pkg_check_modules(TESSERACT QUIET IMPORTED_TARGET tesseract)
		if(TESSERACT_FOUND)
			set(KOCR_TESSERACT_TARGET PkgConfig::TESSERACT)
		endif()
	endif()
endif()

if(OpenCV_FOUND AND KOCR_TESSERACT_TARGET)
	message(STATUS "已找到 Tesseract，已启用 step03_ocr / step04_pipeline")
	add_executable(step03_ocr step03_ocr/main.cpp)
	target_include_directories(step03_ocr PRIVATE ${OpenCV_INCLUDE_DIRS})
	target_link_libraries(step03_ocr PRIVATE ${OpenCV_LIBS} ${KOCR_TESSERACT_TARGET})

	# 第 4 步：实时画面 -> 裁剪 ROI -> 预处理 -> 定时/变化检测 OCR
	add_executable(step04_pipeline step04_pipeline/main.cpp)
	target_include_directories(step04_pipeline PRIVATE ${OpenCV_INCLUDE_DIRS})
	target_link_libraries(step04_pipeline PRIVATE ${OpenCV_LIBS} ${KOCR_TESSERACT_TARGET})
	if(WIN32)
		target_link_libraries(step04_pipeline PRIVATE gdi32 user32)
	endif()
else()
	message(STATUS "未检测到 OpenCV 或 Tesseract，已跳过 step03_ocr / step04_pipeline（安装后重新加载 CMake 即可）")
endif()
