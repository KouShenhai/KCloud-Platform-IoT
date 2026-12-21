#include <opencv2/opencv.hpp>
#include "util/httplib.h"
#include "core/frame_hub.h"
#include <string>
#include <iostream>
#include <csignal>

// 信号回调里只写 sig_atomic_t，保证 100% 异步信号安全
volatile std::sig_atomic_t g_signal_status = 0;

void handle_signal(int sig) {
    g_signal_status = sig;
}

int main() {

    std::signal(SIGINT, handle_signal);
    std::signal(SIGTERM, handle_signal);

    // VGA
    std::string device = "/dev/video1";
    cv::VideoCapture cap(device, cv::CAP_V4L2);

    if (!cap.isOpened()) {
        std::cerr << std::format("打开摄像头失败，请检查 {} 是否存在或被占用\n", device);
        return -1;
    }

    cap.set(cv::CAP_PROP_FOURCC, cv::VideoWriter::fourcc('M', 'J', 'P', 'G'));
    cap.set(cv::CAP_PROP_FRAME_WIDTH, 1920);
    cap.set(cv::CAP_PROP_FRAME_HEIGHT, 1080);
    cap.set(cv::CAP_PROP_FPS, 30);
    cap.set(cv::CAP_PROP_BUFFERSIZE, 2);
    // 关闭自动转 RGB，获取原始 MJPG 数据流
    cap.set(cv::CAP_PROP_CONVERT_RGB, 0);

    std::cout << std::format("打开摄像头 {} 成功 ({}x{} @ {}fps )\n",
                             device,
                             static_cast<int>(cap.get(cv::CAP_PROP_FRAME_WIDTH)),
                             static_cast<int>(cap.get(cv::CAP_PROP_FRAME_HEIGHT)),
                             cap.get(cv::CAP_PROP_FPS));

    // 帧
    FrameHub frameHub;

    // 统一取消源【控制采集线程、所有 HTTP 流线程与服务退出】
    std::stop_source stop_src;

    return 0;
}

//void capture_loop(const std::stop_token& jst,
//                  const std::stop_token& app_jst,
//                  cv::VideoCapture& cap) {
//
//}


