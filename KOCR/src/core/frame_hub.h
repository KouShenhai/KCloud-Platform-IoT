#include <atomic>
#include <memory>
#include <span>
#include <stop_token>
#include <vector>

class FrameHub {
public:
    // 一帧 JPEG 字节数组
    using Frame = std::vector<uint8_t>;
    // 只读的自动回收指针
    using FramePtr = std::shared_ptr<const Frame>;

    // 存入最新一帧
    void publish(std::span<const uint8_t> bytes) {
        auto frame = std::make_shared<const Frame>(bytes.begin(), bytes.end());
        latest_frame_.store(std::move(frame), std::memory_order_release);
        wake_all();
    }

    // 返回只读共享指针：多个 HTTP 客户端共享同一块内存，零拷贝
    FramePtr wait_next(uint64_t& last_id, const std::stop_token& st) const {
        if (st.stop_requested()) {
            return nullptr;
        }

        // 当 frame_id_ == last_id 时挂起，不等时立刻返回
        frame_id_.wait(last_id, std::memory_order_acquire);

        if (st.stop_requested()) {
            return nullptr;
        }

        // 读取最新帧号
        last_id = frame_id_.load(std::memory_order_acquire);
        return latest_frame_.load(std::memory_order_acquire);
    }

    // 服务停止时推进版本号，确保所有阻塞在 wait() 的线程立刻醒来
    void wake_all() {
        // 所有内存写入操作对其他线程可见
        frame_id_.fetch_add(1, std::memory_order_release);
        frame_id_.notify_all();
    }

private:
    std::atomic<FramePtr> latest_frame_{nullptr};
    std::atomic<uint64_t> frame_id_{0};
};
