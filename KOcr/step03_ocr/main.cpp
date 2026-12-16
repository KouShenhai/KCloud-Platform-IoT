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

#include <chrono>
#include <filesystem>
#include <iostream>
#include <string>
#include <vector>

#include <opencv2/opencv.hpp>
#include <tesseract/baseapi.h>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

namespace fs = std::filesystem;

// 自动查找包含 eng.traineddata 的 tessdata 目录（兼容从 KOcr/ 或 build/ 目录运行）
fs::path findTessdataDir(const std::string& custom_dir) {
	std::vector<fs::path> candidates;
	if (!custom_dir.empty()) {
		candidates.emplace_back(custom_dir);
	}
	candidates.emplace_back("tessdata");
	candidates.emplace_back("../tessdata");
	candidates.emplace_back("../../tessdata");
	candidates.emplace_back("/usr/share/tesseract-ocr/5/tessdata");
	candidates.emplace_back("/usr/share/tesseract-ocr/4.00/tessdata");

	for (const auto& dir : candidates) {
		if (fs::exists(dir / "eng.traineddata")) {
			return fs::absolute(dir);
		}
	}
	return {};
}

// 如果用户没有传入图片路径，自动生成一张白底黑字的测试图，方便第一次运行直接看效果
static bool createSampleImage(const fs::path& path) {
	fs::create_directories(path.parent_path());
	cv::Mat sample(260, 760, CV_8UC1, cv::Scalar(255));
	cv::putText(sample, "DEVICE: KOCR-01", {40, 80}, cv::FONT_HERSHEY_SIMPLEX, 1.5, cv::Scalar(0), 3, cv::LINE_AA);
	cv::putText(sample, "TEMP: 26.5C", {40, 155}, cv::FONT_HERSHEY_SIMPLEX, 1.5, cv::Scalar(0), 3, cv::LINE_AA);
	cv::putText(sample, "STATUS: OK 99.8", {40, 230}, cv::FONT_HERSHEY_SIMPLEX, 1.5, cv::Scalar(0), 3, cv::LINE_AA);
	return cv::imwrite(path.string(), sample);
}

// 第 3 步：识别单张图片中的英文和数字（原生 C++ 进程内调用 Tesseract，不启动外部进程）
// 用法：
//   1. 不传参数 -> 自动生成并识别 output/sample_ocr.png
//   2. 传图片路径 -> 例如 step03_ocr output/capture_001.png
//   3. 可选第 2 个参数 -> 指定 tessdata 目录路径
int main(int argc, char* argv[]) {
#ifdef _WIN32
	SetConsoleOutputCP(CP_UTF8);
#endif

	// 1. 准备待识别图片
	fs::path image_path = (argc > 1) ? fs::path(argv[1]) : fs::path("output/sample_ocr.png");
	if (argc <= 1) {
		if (!createSampleImage(image_path)) {
			std::cerr << "生成测试图片失败: " << image_path.string() << std::endl;
			return 1;
		}
		std::cout << "未传入图片，已自动生成测试图: " << fs::absolute(image_path).string() << std::endl;
	}

	// 直接以灰度图读取，减少后续拷贝
	cv::Mat gray = cv::imread(image_path.string(), cv::IMREAD_GRAYSCALE);
	if (gray.empty()) {
		std::cerr << "无法读取图片: " << image_path.string() << std::endl;
		return 1;
	}

	// 2. 查找英文语言包 eng.traineddata
	std::string custom_tessdata = (argc > 2) ? argv[2] : "";
	fs::path tessdata_dir = findTessdataDir(custom_tessdata);
	if (tessdata_dir.empty()) {
		std::cerr << "未找到语言包 eng.traineddata！" << std::endl;
		std::cerr << "请将其放到 KOcr/tessdata/eng.traineddata（或在命令行第 2 个参数指定目录）。" << std::endl;
		return 1;
	}

	// 3. 初始化 Tesseract（实际工业场景里只需初始化一次，后续每帧复用）
	auto t0 = std::chrono::steady_clock::now();
	tesseract::TessBaseAPI api;
	if (api.Init(tessdata_dir.string().c_str(), "eng", tesseract::OEM_LSTM_ONLY) != 0) {
		std::cerr << "Tesseract 初始化失败，请检查模型目录: " << tessdata_dir.string() << std::endl;
		return 1;
	}

	// 只允许识别英文、数字和常见工业符号，减少误识别
	api.SetPageSegMode(tesseract::PSM_AUTO);
	api.SetVariable("tessedit_char_whitelist", "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz.:-_/ ");
	auto t1 = std::chrono::steady_clock::now();

	// 4. 直接把 OpenCV 内存指针传给 Tesseract（零临时文件拷贝）
	api.SetImage(gray.data, gray.cols, gray.rows, 1, static_cast<int>(gray.step));
	api.SetSourceResolution(70);

	char* raw_text = api.GetUTF8Text();
	auto t2 = std::chrono::steady_clock::now();

	std::string result = raw_text ? raw_text : "";
	delete[] raw_text;
	api.End();

	auto init_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
	auto ocr_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t2 - t1).count();

	std::cout << "=== KOcr Step 03: 单图英文/数字识别 ===" << std::endl;
	std::cout << "识别图片  : " << fs::absolute(image_path).string() << std::endl;
	std::cout << "模型目录  : " << tessdata_dir.string() << std::endl;
	std::cout << "加载耗时  : " << init_ms << " ms（仅首次初始化）" << std::endl;
	std::cout << "识别耗时  : " << ocr_ms << " ms" << std::endl;
	std::cout << "--- 识别结果 ---" << std::endl;
	std::cout << result << std::endl;
	return 0;
}
