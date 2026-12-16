/*
 * Copyright (c) 2022-2026 KCloud-Platform-IoT Author or Authors. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

#include <filesystem>
#include <iostream>
#include <string>

#ifdef _WIN32
#include <windows.h>
#endif

// 第 1 步：零依赖入门 Demo
// 目标：只用 C++ 标准库 + CMake 跑通编译与运行，先不安装 OpenCV / Tesseract。
int main(int argc, char* argv[]) {
#ifdef _WIN32
	// 防止 Windows 终端输出中文时乱码
	SetConsoleOutputCP(CP_UTF8);
#endif

	// 1. 读取命令行参数，默认 "0"（第 2 步会代表 VGA-USB 采集卡或摄像头）
	std::string source = (argc > 1) ? argv[1] : "0";

	// 2. 判断输入源类型（starts_with 是 C++20 写法，第 2 步会交给 OpenCV 打开）
	bool is_rtsp = source.starts_with("rtsp://");

	// 3. 准备截图保存目录（后续抓取的画面会存到这里）
	std::filesystem::path output_dir = "output";
	std::filesystem::create_directories(output_dir);

	std::cout << "=== KOcr Step 01: 环境验证 ===" << std::endl;
	std::cout << "当前输入源: " << source << std::endl;
	std::cout << "输入源类型: " << (is_rtsp ? "RTSP 视频流" : "本地采集设备(如 VGA-USB 采集卡/摄像头)") << std::endl;
	std::cout << "截图目录  : " << std::filesystem::absolute(output_dir).string() << std::endl;
	std::cout << "运行状态  : OK，第 1 步已跑通！" << std::endl;
	return 0;
}
