#include <opencv2/opencv.hpp>
#include "util/httplib.h"
#include "core/frame_hub.h"
#include <string>
#include <iostream>
#include <csignal>
#include "util/json.hpp"
#include <netinet/tcp.h>

using namespace std::chrono_literals;
using json = nlohmann::json;

// 信号回调里只写 sig_atomic_t，保证 100% 异步信号安全
volatile std::sig_atomic_t g_signal_status = 0;

struct AppConfig {
    std::string tenantCode = "laokouyun";
    std::string gatewaySn = "KOCR10000";
    std::string deviceSn = "HHL10000";
    std::string device = "/dev/video0";
    std::string host = "0.0.0.0";
    int port = 9527;
    int maxStreamNum = 10;
};

void handle_signal(int sig) {
    g_signal_status = sig;
}

void capture_loop(const std::stop_token& app_st,
                  cv::VideoCapture& capture,
                  FrameHub& frame_hub) {
    cv::Mat raw_frame;
    while (!app_st.stop_requested()) {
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
        cfg.tenantCode = j.value("tenantCode", cfg.tenantCode);
        cfg.gatewaySn = j.value("gatewaySn", cfg.gatewaySn);
        cfg.deviceSn = j.value("deviceSn", cfg.deviceSn);
        cfg.device = j.value("device", cfg.device);
        cfg.host   = j.value("host", cfg.host);
        cfg.port   = j.value("port", cfg.port);
        cfg.maxStreamNum   = j.value("maxStreamNum", cfg.maxStreamNum);
    } catch (const json::exception& e) {
        std::cerr << std::format("解析 JSON 失败 ({})，将使用默认配置\n", e.what());
    }
    return cfg;
}

int main() {
    AppConfig cfg = load_config("config.json");
    std::cout << std::format("tenantCode: {}, gatewaySn: {}, deviceSn: {}, device: {}, host: {}, port: {}, maxStreamNum:{}\n",
                             cfg.tenantCode,
                             cfg.gatewaySn,
                             cfg.deviceSn,
                             cfg.device,
                             cfg.host,
                             cfg.port,
                             cfg.maxStreamNum);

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
    capture.set(cv::CAP_PROP_BUFFERSIZE, 1);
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
    std::atomic<int> active_streams{0};

    // 一旦收到停止请求，自动联动唤醒等待帧并停掉 HTTP 服务
    std::stop_callback on_stop(stop_src.get_token(), [&http_server, &frame_hub]() {
        frame_hub.wake_all();
        http_server.stop();
    });

    // 关闭信号监听
    std::jthread signal_watcher([&](const std::stop_token& jst) {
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
    std::jthread capture_thread(capture_loop, stop_src.get_token(), std::ref(capture), std::ref(frame_hub));

    // 扩容线程池，避免视频流占满默认线程导致其他接口卡死
    http_server.new_task_queue = [&cfg] {
        return new httplib::ThreadPool(cfg.maxStreamNum + 4);
    };

    // 开启 TCP_NODELAY，彻底消除 Nagle 算法导致的每帧 40~200ms 卡顿
    http_server.set_socket_options([](socket_t sock) {
        int yes = 1;
        setsockopt(sock, IPPROTO_TCP, TCP_NODELAY,
                   reinterpret_cast<const char*>(&yes), sizeof(yes));
    });

    // 防止死连接永久锁死线程
    http_server.set_write_timeout(5, 0);

    // 视频流
    http_server.Get("/api/v1/stream", [&frame_hub, &stop_src, &active_streams, &cfg](const httplib::Request&, httplib::Response& res) {
        // 连接数限流，防止打满线程池
        if (active_streams.load(std::memory_order_relaxed) >= cfg.maxStreamNum) {
            res.status = 503;
            res.set_content("Too many stream clients", "text/plain");
            return;
        }
        // 请求头配置
        res.set_header("Access-Control-Allow-Origin", "*");
        res.set_header("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
        res.set_header("Pragma", "no-cache");
        res.set_header("Connection", "close");
        // 防止 Nginx 缓冲
        res.set_header("X-Accel-Buffering", "no");
        res.set_chunked_content_provider("multipart/x-mixed-replace; boundary=frame",[&frame_hub, &active_streams, st = stop_src.get_token()](std::size_t, httplib::DataSink& sink) -> bool {
                    active_streams.fetch_add(1, std::memory_order_relaxed);
                    // 局部变量
                    struct Guard {
                        std::atomic<int>& cnt;
                        ~Guard() {
                            cnt.fetch_sub(1, std::memory_order_relaxed);
                        }
                    }
                    guard{
                        active_streams
                    };

                    uint64_t last_id = 0;
                    std::string packet;
                    // 1080p MJPG 预分配 1M，避免反复扩容
                    packet.reserve(1024 * 1024);

                    while (!st.stop_requested() && sink.is_writable()) {
                        auto frame = frame_hub.wait_next(last_id, st);
                        if (!frame) {
                            break;
                        }
                        packet.clear();
                        std::format_to(std::back_inserter(packet),
                                "--frame\r\n"
                                "Content-Type: image/jpeg\r\n"
                                "Content-Length: {}\r\n\r\n",
                                frame->size());
                        packet.append(reinterpret_cast<const char*>(frame->data()), frame->size());
                        packet.append("\r\n", 2);

                        if (!sink.write(packet.data(), packet.size())) {
                            return false;
                        }
                    }

                    sink.done();
                    return false;
                });
    });

    http_server.listen(cfg.host, cfg.port);
    // 离开作用域前触发停止，jthread 会自动 join 回收
    stop_src.request_stop();
    return 0;
}


