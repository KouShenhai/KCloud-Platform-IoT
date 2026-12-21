#include <opencv2/opencv.hpp>
#include "util/httplib.h"
#include "core/frame_hub.h"
#include <string>
#include <iostream>
#include <csignal>
#include "util/json.hpp"

using namespace std::chrono_literals;
using json = nlohmann::json;

// 信号回调里只写 sig_atomic_t，保证 100% 异步信号安全
volatile std::sig_atomic_t g_signal_status = 0;

struct AppConfig {
    std::string deviceSn = "KOCR10000";
    std::string device = "/dev/video1";
    std::string host = "0.0.0.0";
    int port = 9527;
};

void handle_signal(int sig) {
    g_signal_status = sig;
}

void capture_loop(std::stop_token jst,
                  std::stop_token app_st,
                  cv::VideoCapture& capture,
                  FrameHub& frame_hub) {
    cv::Mat raw_frame;
    while (!jst.stop_requested() && !app_st.stop_requested()) {
        if (!capture.read(raw_frame) || raw_frame.empty()) {
            std::this_thread::sleep_for(5ms);
            continue;
        }
        if (raw_frame.isContinuous()) {
            frame_hub.publish({
                raw_frame.ptr<uint8_t>(),
                    raw_frame.total() * raw_frame.elemSize()
            });
        }
    }
    capture.release();
}

AppConfig load_config(const std::string& path) {
    AppConfig cfg;
    std::ifstream file(path);
    if (!file.is_open()) {
        namespace fs = std::filesystem;
        std::cerr << std::format(
                "无法打开配置文件: {}\n"
                "  当前工作目录: {}\n"
                "  实际查找路径: {}\n"
                "  系统错误原因: {}\n",
                path,
                fs::current_path().string(),
                fs::absolute(path).string(),
                std::strerror(errno)
        );
        return cfg;
    }
    try {
        json j = json::parse(file);
        cfg.deviceSn = j.value("deviceSn", cfg.deviceSn);
        cfg.device = j.value("device", cfg.device);
        cfg.host   = j.value("host", cfg.host);
        cfg.port   = j.value("port", cfg.port);
    } catch (const json::exception& e) {
        std::cerr << std::format("解析 JSON 失败 ({})，将使用默认配置\n", e.what());
    }
    return cfg;
}

int main() {
    AppConfig cfg = load_config("config.json");
    std::cout << std::format("deviceSn: {}, device: {}, host: {}, port: {}\n",
                             cfg.deviceSn,
                             cfg.device,
                             cfg.host,
                             cfg.port);

    std::signal(SIGINT, handle_signal);
    std::signal(SIGTERM, handle_signal);

    // VGA
    cv::VideoCapture capture(cfg.device, cv::CAP_V4L2);

    if (!capture.isOpened()) {
        std::cerr << std::format("打开摄像头失败，请检查 {} 是否存在或被占用\n", cfg.device);
        return -1;
    }

    capture.set(cv::CAP_PROP_FOURCC, cv::VideoWriter::fourcc('M', 'J', 'P', 'G'));
    capture.set(cv::CAP_PROP_FRAME_WIDTH, 1920);
    capture.set(cv::CAP_PROP_FRAME_HEIGHT, 1080);
    capture.set(cv::CAP_PROP_FPS, 30);
    capture.set(cv::CAP_PROP_BUFFERSIZE, 2);
    // 关闭自动转 RGB，获取原始 MJPG 数据流
    capture.set(cv::CAP_PROP_CONVERT_RGB, 0);

    std::cout << std::format("打开摄像头 {} 成功 ({}x{} @ {}fps )\n",
                             cfg.device,
                             static_cast<int>(capture.get(cv::CAP_PROP_FRAME_WIDTH)),
                             static_cast<int>(capture.get(cv::CAP_PROP_FRAME_HEIGHT)),
                             capture.get(cv::CAP_PROP_FPS));

    // 帧
    FrameHub frame_hub;
    // HTTP Server
    httplib::Server http_server;
    // 统一取消源：控制采集线程、所有 HTTP 流线程与服务退出
    std::stop_source stop_src;

    // 一旦收到停止请求，自动联动唤醒等待帧并停掉 HTTP 服务
    std::stop_callback on_stop(stop_src.get_token(), [&http_server, &frame_hub]() {
        frame_hub.wake_all();
        http_server.stop();
    });

    // 关闭信号监听
    std::jthread signal_watcher([&](std::stop_token jst) {
        while (!jst.stop_requested()) {
            if (g_signal_status != 0) {
                stop_src.request_stop();
                std::cout << "已停止OCR服务\n";
                break;
            }
            std::this_thread::sleep_for(50ms);
        }
    });

    // 启动采集线程，同时传入 app_st 响应全局停止
    std::jthread capture_thread(capture_loop, stop_src.get_token(), stop_src.get_token(), std::ref(capture), std::ref(frame_hub));

    http_server.listen(cfg.host, cfg.port);

    return 0;
}


