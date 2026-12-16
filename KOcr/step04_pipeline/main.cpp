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
#include <chrono>
#include <cstdio>
#include <ctime>
#include <filesystem>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

#include <opencv2/opencv.hpp>
#include <tesseract/baseapi.h>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

// 抓取 Windows 主屏幕并转为 OpenCV 图像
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
	bi.bmiHeader.biHeight = -height;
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

namespace fs = std::filesystem;

bool isNumber(const std::string& text) {
	return !text.empty() && std::all_of(text.begin(), text.end(), [](unsigned char ch) {
		return std::isdigit(ch) != 0;
	});
}

bool isStaticImage(const std::string& source) {
	std::string ext = fs::path(source).extension().string();
	std::transform(ext.begin(), ext.end(), ext.begin(), [](unsigned char ch) {
		return static_cast<char>(std::tolower(ch));
	});
	return ext == ".png" || ext == ".jpg" || ext == ".jpeg" || ext == ".bmp";
}

bool parseRoi(const std::string& text, cv::Rect& roi) {
	int x = 0, y = 0, w = 0, h = 0;
	if (std::sscanf(text.c_str(), "%d,%d,%d,%d", &x, &y, &w, &h) == 4 && w > 0 && h > 0) {
		roi = cv::Rect(x, y, w, h);
		return true;
	}
	return false;
}

cv::Rect clampRoi(const cv::Rect& roi, const cv::Size& frame_size) {
	cv::Rect bounds(0, 0, frame_size.width, frame_size.height);
	cv::Rect clipped = roi & bounds;
	if (clipped.width <= 0 || clipped.height <= 0) {
		return bounds;
	}
	return clipped;
}

fs::path findTessdataDir() {
	const std::vector<fs::path> candidates = {
		"tessdata",
		"../tessdata",
		"../../tessdata",
		"/usr/share/tesseract-ocr/5/tessdata",
		"/usr/share/tesseract-ocr/4.00/tessdata",
	};
	for (const auto& dir : candidates) {
		if (fs::exists(dir / "eng.traineddata")) {
			return fs::absolute(dir);
		}
	}
	return {};
}

std::string currentTimeStr() {
	auto now = std::chrono::system_clock::to_time_t(std::chrono::system_clock::now());
	std::tm tm_now{};
#ifdef _WIN32
	localtime_s(&tm_now, &now);
#else
	localtime_r(&now, &tm_now);
#endif
	std::ostringstream oss;
	oss << std::put_time(&tm_now, "%H:%M:%S");
	return oss.str();
}

// 将多行 OCR 输出整理成单行，去掉首尾空白
std::string normalizeText(const std::string& raw) {
	std::istringstream iss(raw);
	std::string line;
	std::string joined;
	while (std::getline(iss, line)) {
		auto first = line.find_first_not_of(" \t\r\n");
		if (first == std::string::npos) {
			continue;
		}
		auto last = line.find_last_not_of(" \t\r\n");
		if (!joined.empty()) {
			joined += " | ";
		}
		joined += line.substr(first, last - first + 1);
	}
	return joined;
}

// 工业画面预处理：灰度 -> 小字放大 -> 深色背景自动反色 -> Otsu 二值化 -> 加白边
cv::Mat preprocessForOcr(const cv::Mat& roi_img) {
	cv::Mat gray;
	if (roi_img.channels() == 3) {
		cv::cvtColor(roi_img, gray, cv::COLOR_BGR2GRAY);
	} else {
		gray = roi_img.clone();
	}

	// ROI 较矮时放大 2 倍，让小号字体更接近 Tesseract 最佳识别尺寸
	if (gray.rows < 80) {
		cv::resize(gray, gray, cv::Size(), 2.0, 2.0, cv::INTER_CUBIC);
	}

	// 深色模式界面或黑底工业仪表盘，反色为“白底黑字”可显著提高准确率
	if (cv::mean(gray)[0] < 127.0) {
		cv::bitwise_not(gray, gray);
	}

	cv::Mat binary;
	cv::threshold(gray, binary, 0, 255, cv::THRESH_BINARY | cv::THRESH_OTSU);

	// 四周留白，避免贴边字符被 Tesseract 漏掉
	cv::Mat padded;
	cv::copyMakeBorder(binary, padded, 12, 12, 12, 12, cv::BORDER_CONSTANT, cv::Scalar(255));
	return padded;
}

// 执行一次 OCR 并返回识别文本与耗时（毫秒）
std::pair<std::string, long long> runOcr(tesseract::TessBaseAPI& api, const cv::Mat& processed) {
	auto t0 = std::chrono::steady_clock::now();
	api.SetImage(processed.data, processed.cols, processed.rows, 1, static_cast<int>(processed.step));
	api.SetSourceResolution(70);
	char* raw = api.GetUTF8Text();
	auto t1 = std::chrono::steady_clock::now();

	std::string text = raw ? normalizeText(raw) : "";
	delete[] raw;
	auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
	return {text, ms};
}

// 第 4 步：串联 实时画面 -> 裁剪 ROI -> 预处理 -> 定时/变化检测 OCR
// 用法：
//   step04_pipeline [输入源] [ROI: x,y,w,h] [识别间隔毫秒]
// 示例：
//   step04_pipeline                                   -> 截本机屏幕，默认 ROI，每 500ms 检测一次
//   step04_pipeline rtsp://127.0.0.1:18554/live/test  -> RTSP 视频流
//   step04_pipeline 0 100,200,400,120 300             -> VGA-USB 采集卡，指定 ROI，每 300ms 检测
//   step04_pipeline test.png 100,200,400,120          -> 单张图片直接识别一次并退出
int main(int argc, char* argv[]) {
#ifdef _WIN32
	SetConsoleOutputCP(CP_UTF8);
	SetProcessDPIAware();
#endif

	std::string source = (argc > 1) ? argv[1] : "screen";
	cv::Rect user_roi;
	bool has_user_roi = false;
	if (argc > 2) {
		if (!parseRoi(argv[2], user_roi)) {
			std::cerr << "ROI 参数格式错误，请使用 x,y,w,h（例如 100,200,400,120）。" << std::endl;
			return 1;
		}
		has_user_roi = true;
	}
	int interval_ms = (argc > 3 && isNumber(argv[3])) ? std::max(50, std::stoi(argv[3])) : 500;

	// 1. 初始化 Tesseract（只加载一次，后续每帧复用）
	fs::path tessdata_dir = findTessdataDir();
	if (tessdata_dir.empty()) {
		std::cerr << "未找到 KOcr/tessdata/eng.traineddata，请先完成第 3 步语言包下载。" << std::endl;
		return 1;
	}

	tesseract::TessBaseAPI api;
	if (api.Init(tessdata_dir.string().c_str(), "eng", tesseract::OEM_LSTM_ONLY) != 0) {
		std::cerr << "Tesseract 初始化失败: " << tessdata_dir.string() << std::endl;
		return 1;
	}
	api.SetPageSegMode(tesseract::PSM_AUTO);
	api.SetVariable("tessedit_char_whitelist", "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz.:-_/ ");

	// 2. 单张图片快速模式（无弹窗，方便直接测试 ROI 和预处理效果）
	if (isStaticImage(source)) {
		cv::Mat img = cv::imread(source, cv::IMREAD_COLOR);
		if (img.empty()) {
			std::cerr << "无法读取图片: " << source << std::endl;
			api.End();
			return 1;
		}
		cv::Rect roi = has_user_roi ? clampRoi(user_roi, img.size()) : cv::Rect(0, 0, img.cols, img.rows);
		cv::Mat processed = preprocessForOcr(img(roi));
		auto [text, ms] = runOcr(api, processed);
		std::cout << "=== KOcr Step 04: 单图测试 ===" << std::endl;
		std::cout << "图片: " << source << " | ROI: " << roi.x << "," << roi.y << "," << roi.width << "," << roi.height << std::endl;
		std::cout << "耗时: " << ms << " ms | 结果: " << (text.empty() ? "(空)" : text) << std::endl;
		api.End();
		return 0;
	}

	// 3. 打开实时视频源（screen / 摄像头 / 本地视频 / RTSP）
	bool is_screen = (source == "screen");
	cv::VideoCapture cap;
	if (is_screen) {
#ifndef _WIN32
		std::cerr << "Linux 下暂不支持 screen 模式，请传入 0、本地视频、图片或 rtsp:// 地址。" << std::endl;
		api.End();
		return 1;
#endif
	} else {
		bool opened = isNumber(source) ? cap.open(std::stoi(source)) : cap.open(source);
		if (!opened) {
			std::cerr << "无法打开视频源: " << source << std::endl;
			api.End();
			return 1;
		}
		if (source.starts_with("rtsp://")) {
			// 减小 RTSP 内部缓冲，降低实时画面延迟
			cap.set(cv::CAP_PROP_BUFFERSIZE, 1);
		}
	}

	fs::path output_dir = "output";
	fs::create_directories(output_dir);

	std::cout << "=== KOcr Step 04: 实时画面 + ROI + OCR ===" << std::endl;
	std::cout << "输入源  : " << source << " | 识别间隔: " << interval_ms << " ms" << std::endl;
	std::cout << "快捷键  : 点击预览窗后 [R] 框选ROI  [空格] 立即识别  [S] 保存截图  [Q/ESC] 退出" << std::endl;

	const std::string window_name = "KOcr Step 04 - [R] ROI, [Space] OCR, [S] Save, [Q] Quit";
	cv::namedWindow(window_name, cv::WINDOW_NORMAL);
	cv::resizeWindow(window_name, 960, 540);

	cv::Rect roi;
	bool roi_initialized = false;
	cv::Mat prev_roi_gray;
	cv::Mat last_processed;
	std::string last_text;
	long long last_ocr_ms = 0;
	int saved_count = 0;
	auto last_ocr_time = std::chrono::steady_clock::now() - std::chrono::milliseconds(interval_ms);
	bool force_ocr = true;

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

		// 首帧确定默认 ROI（左上偏中区域），方便直接运行体验
		if (!roi_initialized) {
			if (has_user_roi) {
				roi = clampRoi(user_roi, frame.size());
			} else {
				roi = cv::Rect(frame.cols / 6, frame.rows / 6, frame.cols / 2, frame.rows / 4);
			}
			roi_initialized = true;
			std::cout << "当前 ROI: " << roi.x << "," << roi.y << "," << roi.width << "," << roi.height
				<< "（按 R 可用鼠标重新框选）" << std::endl;
		}

		// 4. 定时 + 画面变化检测，避免静止画面重复消耗 CPU
		auto now = std::chrono::steady_clock::now();
		bool time_ready = std::chrono::duration_cast<std::chrono::milliseconds>(now - last_ocr_time).count() >= interval_ms;
		if (force_ocr || time_ready) {
			cv::Mat roi_bgr = frame(roi);
			cv::Mat roi_gray;
			cv::cvtColor(roi_bgr, roi_gray, cv::COLOR_BGR2GRAY);

			bool changed = force_ocr || prev_roi_gray.empty() || prev_roi_gray.size() != roi_gray.size();
			if (!changed) {
				cv::Mat diff;
				cv::absdiff(roi_gray, prev_roi_gray, diff);
				changed = (cv::mean(diff)[0] >= 1.5);
			}

			if (changed) {
				prev_roi_gray = roi_gray;
				last_processed = preprocessForOcr(roi_bgr);
				auto [text, ms] = runOcr(api, last_processed);
				last_ocr_ms = ms;

				if (force_ocr || text != last_text) {
					last_text = text;
					std::cout << "[" << currentTimeStr() << "] (" << ms << " ms) "
						<< (text.empty() ? "(未识别到英文/数字)" : text) << std::endl;
				}
			}

			last_ocr_time = now;
			force_ocr = false;
		}

		// 5. 在预览画面上绘制绿色 ROI 框与最新识别结果
		cv::Mat display = frame.clone();
		cv::rectangle(display, roi, cv::Scalar(0, 255, 0), 2);
		std::string label = last_text.empty() ? "(waiting...)" : last_text;
		if (label.size() > 60) {
			label = label.substr(0, 60) + "...";
		}
		label += " [" + std::to_string(last_ocr_ms) + "ms]";
		int text_y = std::max(30, roi.y - 10);
		cv::putText(display, label, {roi.x, text_y}, cv::FONT_HERSHEY_SIMPLEX, 0.8, cv::Scalar(0, 255, 0), 2, cv::LINE_AA);

		cv::imshow(window_name, display);

		int key = cv::waitKey(30);
		if (key == 'r' || key == 'R') {
			std::cout << "请用鼠标拖选识别区域，按 [回车] 确认，按 [C] 取消..." << std::endl;
			cv::Rect picked = cv::selectROI(window_name, frame, true, false);
			if (picked.width > 0 && picked.height > 0) {
				roi = clampRoi(picked, frame.size());
				prev_roi_gray.release();
				force_ocr = true;
				std::cout << "已更新 ROI: " << roi.x << "," << roi.y << "," << roi.width << "," << roi.height << std::endl;
			}
		} else if (key == ' ') {
			force_ocr = true;
		} else if (key == 's' || key == 'S') {
			++saved_count;
			std::ostringstream prefix;
			prefix << std::setw(3) << std::setfill('0') << saved_count;
			fs::path frame_path = output_dir / ("frame_" + prefix.str() + ".png");
			fs::path roi_path = output_dir / ("roi_" + prefix.str() + ".png");
			cv::imwrite(frame_path.string(), frame);
			if (!last_processed.empty()) {
				cv::imwrite(roi_path.string(), last_processed);
			}
			std::cout << "已保存原图与预处理 ROI: " << fs::absolute(frame_path).string() << std::endl;
		} else if (key == 'q' || key == 'Q' || key == 27) {
			break;
		}

		if (cv::getWindowProperty(window_name, cv::WND_PROP_VISIBLE) < 1) {
			break;
		}
	}

	api.End();
	return 0;
}
