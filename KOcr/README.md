# Ubuntu 24.04

## 协议
- `视频采集卡`把模拟 `VGA 信号`转换为标准 `USB 视频流`（`UVC 协议`）

## 环境

```shell
sudo apt install v4l-utils
# 查看视频设备（通常为 /dev/video0）
ls -l /dev/video*
# 查看采集卡支持的格式（如 YUYV、MJPG）和分辨率
v4l2-ctl -d /dev/video1 --list-formats-ext
```

## OpenCV

```shell
# 安装OpenCV
sudo apt update
sudo apt install -y libopencv-dev
# 验证OpenCV
pkg-config --modversion opencv4
```

## 构建

```shell
sudo apt install cmake
mkdir build && cd build
make clean
cmake .. && make -j
./ocr
```

# Ubuntu 20.04

```shell
# 升级cmake
sudo apt remove cmake    # 卸载旧的（可选）
hash -r                  # 刷新命令缓存
cmake --version
# 安装cmake
sudo apt  install cmake-mozilla
```