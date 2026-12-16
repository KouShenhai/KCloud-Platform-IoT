# KOcr

面向工业物联网场景的 C++ 视频画面截帧与英文/数字 OCR 识别模块，按**从易到难、每步独立可运行**的方式逐步实现。

## 先了解 VGA 和 RTSP（避坑）

- 电脑自带的 VGA 口是**输出口**（接显示器），不能直接插另一台设备的 VGA 线来读取画面。
- 工业现场采集 VGA 画面通常有两种硬件方式：
  - **VGA 转 USB 采集卡**：插到电脑后会被系统识别成普通摄像头，在 OpenCV 里用编号 `0`、`1` 打开。
  - **VGA 转 RTSP 编码器**（或网络摄像头）：输出 `rtsp://...` 地址，在 OpenCV 里用地址直接打开。
- 还没有采集卡时，可以先用 **笔记本摄像头**、**本地测试视频**，或本仓库 `KAudio-Video` 中的 ZLMediaKit（RTSP 默认映射端口 `18554`）来练习。

## 分步实现路线

| 步骤    | 目录                | 本步目标                                                 | 新增依赖               | 状态  |
|-------|-------------------|------------------------------------------------------|--------------------|-----|
| 第 1 步 | `step01_hello`    | 跑通 C++20 + CMake 编译运行，接收输入源参数并创建 `output/` 目录        | 无（零依赖）             | 已完成 |
| 第 2 步 | `step02_capture`  | 打开 VGA 采集卡（`0`）或 RTSP 流，预览画面并按键/定时截图                 | OpenCV             | 待开始 |
| 第 3 步 | `step03_ocr`      | 识别单张图片中的英文和数字（`eng` 模型 + 字符白名单）                      | Tesseract          | 待开始 |
| 第 4 步 | `step04_pipeline` | 串联：实时截帧 → 裁剪 ROI / 灰度 / 二值化 → OCR 输出结果               | OpenCV + Tesseract | 待开始 |
| 第 5 步 | `step05_iot`      | 工业增强：断流重连、配置文件、结果去重，对接 `KEdge-Gateway` / MQTT / HTTP | 按需                 | 待开始 |

## 当前目录结构

```text
KOcr/
├── .gitignore            # 忽略 build/ 和 output/ 等生成文件
├── CMakeLists.txt        # CMake 构建配置（Windows / Linux 通用）
├── README.md             # 说明文档
└── step01_hello/
    └── main.cpp          # 第 1 步源码（零依赖）
```

## 第 1 步：编译与运行

先进入 `KOcr` 目录：

```powershell
cd KOcr
```

> 提示：如果终端提示找不到 `cmake`，把 CMake 的 `bin` 目录加入系统 `PATH`，或把下面命令中的 `cmake` 替换为完整路径。

### 方式一：CLion（最省事）

直接用 CLion 打开 `KOcr` 文件夹，等待 CMake 加载完成后，点击运行 `step01_hello` 即可。

### 方式二：Windows PowerShell（Visual Studio / MSVC，推荐）

后续第 2 步接入 OpenCV 和 Tesseract 时，MSVC 在 Windows 下最省心：

```powershell
cmake -B build -G "Visual Studio 17 2022"
cmake --build build --config Release

# 默认测试本地采集设备（编号 0）
.\build\Release\step01_hello.exe

# 测试 RTSP 地址
.\build\Release\step01_hello.exe rtsp://127.0.0.1:18554/live/test
```

### 方式三：Windows PowerShell（MinGW `g++`）

```powershell
cmake -B build -G "MinGW Makefiles"
cmake --build build
.\build\step01_hello.exe
```

### 方式四：Linux（工控机 / 边缘盒子 / 虚拟机）

建议使用 **Ubuntu 24.04 LTS**（GCC 13，或至少 Ubuntu 22.04 / Debian 12，确保 GCC >= 11 且 CMake >= 3.20）：

```bash
# 首次运行需安装基础编译工具
sudo apt update && sudo apt install -y g++ cmake make

# Release 模式编译（开启性能优化）并运行
cmake -B build -DCMAKE_BUILD_TYPE=Release
cmake --build build -j
./build/step01_hello
./build/step01_hello rtsp://127.0.0.1:18554/live/test
```

## 第 1 步代码速读

- `main(int argc, char* argv[])`：接收命令行参数，`argc` 是参数个数，`argv[1]` 是传入的第一个参数（比如 `0` 或 `rtsp://...`）。
- `source.starts_with("rtsp://")`：C++20 新增的字符串前缀判断方法，比旧写法更直观。
- `SetConsoleOutputCP(CP_UTF8)`：让 Windows 控制台按 UTF-8 显示中文，避免乱码（Linux 下不会编译这行）。
- `std::filesystem::create_directories("output")`：自动创建 `output/` 文件夹（已存在时不会报错），后续截图都放这里。

## 下一步

确认第 1 步能正常编译运行后，再进入 **第 2 步**：安装 **OpenCV**，用不到 40 行代码打开 VGA 采集卡或 RTSP 实时画面并保存截图。
