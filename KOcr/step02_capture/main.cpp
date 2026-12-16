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

#include <algorithm>
#include <cctype>
#include <filesystem>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <string>

#include <opencv2/opencv.hpp>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

// 抓取 Windows 主屏幕并转为 OpenCV 图像（没有摄像头或 RTSP 时用于练习）
cv::Mat captureScreen() {
	int width = GetSystemMetrics(SM_CXSCREEN);
	int height = GetSystemMetrics(SM_CYSCREEN);
	if (width <= 0 || height <= 0) {
		return {};
	}

	HDC screen_dc = GetDC(nullptr);
	HDC mem_dc = CreateCompatibleDC(screen_dc);
	HBITMAP bitmap = CreateCompatibleBitmap(screen_dc, width, height);
	HGDIOBJ old_obj = SelectObject(mem_dc, bitmap);
	BitBlt(mem_dc, 0, 0, width, height, screen_dc, 0, 0, SRCCOPY);

	BITMAPINFO bi{};
	bi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
	bi.bmiHeader.biWidth = width;
	bi.bmiHeader.biHeight = -height; // 负值表示从上到下存储，与 OpenCV 方向一致
	bi.bmiHeader.biPlanes = 1;
	bi.bmiHeader.biBitCount = 32;
	bi.bmiHeader.biCompression = BI_RGB;

	cv::Mat bgra(height, width, CV_8UC4);
	GetDIBits(mem_dc, bitmap, 0, static_cast<UINT>(height), bgra.data, &bi, DIB_RGB_COLORS);

	SelectObject(mem_dc, old_obj);
	DeleteObject(bitmap);
	DeleteDC(mem_dc);
	ReleaseDC(nullptr, screen_dc);

	cv::Mat bgr;
	cv::cvtColor(bgra, bgr, cv::COLOR_BGRA2BGR);
	return bgr;
}
#endif

bool isNumber(const std::string& text) {
	return !text.empty() && std::all_of(text.begin(), text.end(), [](unsigned char ch) {
		return std::isdigit(ch) != 0;
	});
}

// 第 2 步：打开实时画面并手动截图
// 支持 4 种输入源：
//   1. 不传参数或传 screen -> 抓取本机 Windows 屏幕（默认，无需额外硬件）
//   2. 传本地视频路径     -> 例如 test.mp4
//   3. 传设备编号         -> 例如 0（VGA-USB 采集卡或摄像头）
//   4. 传 RTSP 地址       -> 例如 rtsp://127.0.0.1:18554/live/test
int main(int argc, char* argv[]) {
#ifdef _WIN32
	SetConsoleOutputCP(CP_UTF8);
	// 避免高分屏缩放（如 125%/150%）导致只截到屏幕左上角
	SetProcessDPIAware();
#endif

	std::string source = (argc > 1) ? argv[1] : "screen";
	bool is_screen = (source == "screen");
	cv::VideoCapture cap;

	if (is_screen) {
#ifndef _WIN32
		std::cerr << "Linux 下暂不支持 screen 模式，请传入 0、本地视频路径或 rtsp:// 地址。" << std::endl;
		return 1;
#endif
	} else {
		bool opened = isNumber(source) ? cap.open(std::stoi(source)) : cap.open(source);
		if (!opened) {
			std::cerr << "无法打开视频源: " << source << std::endl;
			return 1;
		}
	}

	std::filesystem::path output_dir = "output";
	std::filesystem::create_directories(output_dir);

	std::cout << "=== KOcr Step 02: 画面预览与截图 ===" << std::endl;
	std::cout << "当前输入源: " << source << std::endl;
	std::cout << "操作提示  : 点击预览窗口后，按 [S] 或 [空格] 截图，按 [Q] 或 [ESC] 退出。" << std::endl;

	// OpenCV 在 Windows 下的窗口标题不支持直接显示 UTF-8 中文，这里用英文避免乱码
	const std::string window_name = "KOcr Step 02 - [S/Space] Save, [Q/ESC] Quit";
	cv::namedWindow(window_name, cv::WINDOW_NORMAL);
	cv::resizeWindow(window_name, 960, 540);

	int saved_count = 0;
	while (true) {
		cv::Mat frame;
		if (is_screen) {
#ifdef _WIN32
			frame = captureScreen();
#endif
		} else {
			cap.read(frame);
		}

		if (frame.empty()) {
			std::cout << "画面结束或读取失败，程序退出。" << std::endl;
			break;
		}

		cv::imshow(window_name, frame);

		// 等待 30 毫秒（约 30 FPS）并读取按键
		int key = cv::waitKey(30);
		if (key == 's' || key == 'S' || key == ' ') {
			std::ostringstream filename;
			filename << "capture_" << std::setw(3) << std::setfill('0') << (++saved_count) << ".png";
			std::filesystem::path save_path = output_dir / filename.str();
			if (cv::imwrite(save_path.string(), frame)) {
				std::cout << "已保存截图: " << std::filesystem::absolute(save_path).string() << std::endl;
			} else {
				std::cerr << "保存截图失败: " << save_path.string() << std::endl;
			}
		} else if (key == 'q' || key == 'Q' || key == 27) {
			break;
		}

		// 点击窗口右上角关闭按钮时退出
		if (cv::getWindowProperty(window_name, cv::WND_PROP_VISIBLE) < 1) {
			break;
		}
	}

	return 0;
}
