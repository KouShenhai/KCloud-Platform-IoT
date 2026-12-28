# KOCR

## Ubuntu 24.04

### 协议
- `视频采集卡`把模拟 `VGA 信号`转换为标准 `USB 视频流`（`UVC 协议`）

### 环境

```shell
sudo apt install v4l-utils
# 查看视频设备（通常为 /dev/video0）
ls -l /dev/video*
# 查看采集卡支持的格式（如 YUYV、MJPG）和分辨率
v4l2-ctl -d /dev/video1 --list-formats-ext
```

```shell
# 安装OpenCV
sudo apt update
sudo apt install -y libopencv-dev
# 验证OpenCV
pkg-config --modversion opencv4
```

### 构建

```shell
sudo apt install cmake
mkdir build && cd build
make clean
cmake .. && make -j
./ocr
```

## Ubuntu 20.04

### 安装

```shell
# 升级cmake
sudo apt remove cmake    # 卸载旧的（可选）
hash -r                  # 刷新命令缓存
cmake --version
# 安装cmake
sudo apt  install cmake-mozilla
```

```shell
# 安装g++-13
# 彻底清理之前残留的源文件和损坏的密钥
sudo rm -f /etc/apt/sources.list.d/*ubuntu-toolchain-r* /usr/share/keyrings/ubuntu-toolchain-r-test.gpg
# 用 IPv4 测试工控机能否直连官方 HTTPS 源
curl -4 -I --connect-timeout 8 https://ppa.launchpadcontent.net/ubuntu-toolchain-r/test/ubuntu/dists/focal/InRelease
# 写入免公钥校验的 HTTPS 源并强制 IPv4 安装
echo "deb [trusted=yes] https://ppa.launchpadcontent.net/ubuntu-toolchain-r/test/ubuntu focal main" \
  | sudo tee /etc/apt/sources.list.d/ubuntu-toolchain-r-test.list
sudo apt -o Acquire::ForceIPv4=true update
sudo apt -o Acquire::ForceIPv4=true install -y gcc-13 g++-13
# g++-13版本
g++-13 --version
# 先把原有的 9 注册进去（优先级 90）
sudo update-alternatives --install /usr/bin/gcc gcc /usr/bin/gcc-9 90 \
  --slave /usr/bin/g++ g++ /usr/bin/g++-9
# 再把 13 注册进去（优先级 130，自动成为默认）
sudo update-alternatives --install /usr/bin/gcc gcc /usr/bin/gcc-13 130 \
  --slave /usr/bin/g++ g++ /usr/bin/g++-13
# g++版本
g++ --version
```
