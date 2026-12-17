# Ubuntu 24.04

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
make clean
cmake .. && make -j
```