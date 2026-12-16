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
| 第 2 步 | `step02_capture`  | 打开本机屏幕 / 本地视频 / VGA 采集卡（`0`） / RTSP 流，预览并按键截图 | OpenCV             | 已完成 |
| 第 3 步 | `step03_ocr`      | 识别单张图片中的英文和数字（`eng` 模型 + 字符白名单）                      | Tesseract          | 已完成 |
| 第 4 步 | `step04_pipeline` | 串联：实时截帧 → 裁剪 ROI / 灰度 / 反色 / 二值化 → 定时 OCR 输出 | OpenCV + Tesseract | 已完成 |
| 第 5 步 | `step05_iot`      | 工业增强：断流重连、配置文件、结果去重，对接 `KEdge-Gateway` / MQTT / HTTP | 按需                 | 待开始 |

## 当前目录结构

```text
KOcr/
├── .gitignore            # 忽略 build/ 和 output/ 等生成文件
├── CMakeLists.txt        # CMake 构建配置（Windows / Linux 通用）
├── README.md             # 说明文档
├── step01_hello/
│   └── main.cpp          # 第 1 步源码（零依赖）
├── step02_capture/
│   └── main.cpp          # 第 2 步源码（OpenCV 预览与截图）
├── step03_ocr/
│   └── main.cpp          # 第 3 步源码（Tesseract 单图英文/数字识别）
├── step04_pipeline/
│   └── main.cpp          # 第 4 步源码（实时画面 + ROI + 预处理 + OCR）
└── tessdata/             # 手动放入 eng.traineddata（已被 .gitignore 忽略）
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

## 第 2 步：OpenCV 实时预览与截图

`step02_capture` 支持 4 种输入源，**默认不传参数直接抓本机 Windows 屏幕**（没有摄像头和 RTSP 也能立刻练习）：

- 默认 / `screen`：抓取本机 Windows 屏幕（预览自己屏幕时出现“画中画/套娃”属正常现象，把预览窗拖到角落即可）。
- `test.mp4`：打开本地视频文件。
- `0`：打开 VGA-USB 采集卡或摄像头。
- `rtsp://...`：打开 RTSP 视频流。

### Windows + CLion 准备步骤（只需做一次）

1. **下载 OpenCV 官方预编译包**：打开 [OpenCV GitHub Releases](https://github.com/opencv/opencv/releases)，下载最新 **OpenCV 4.x 正式版** 的 `opencv-4.x.x-windows.exe`（不要下 alpha/beta 预览版）。
2. **解压到 `D:\`**：双击运行，把解压目录填为 `D:\`（解压后会得到 `D:\opencv\build` 文件夹）。
3. **配置运行时 DLL 环境变量**：把 `D:\opencv\build\x64\vc16\bin` 加入系统环境变量 `PATH`（否则运行时会报找不到 DLL，退出码 `0xC0000135`），加完后**重启 CLion**。
4. **把 CLion 工具链切到 Visual Studio**（因为 OpenCV 官方包只支持 MSVC，不支持 MinGW）：
   - 打开 `Settings -> Build, Execution, Deployment -> Toolchains`
   - 点击 `+` 添加 **Visual Studio**，架构选 `amd64`，把它拖到列表最上面（设为默认）
   - 点击 `Tools -> CMake -> Reset Cache and Reload Project`
   - 看到 CMake 控制台打印 `已找到 OpenCV 4.x.x` 即成功。

*(Linux / Ubuntu 虚拟机只需执行 `sudo apt install -y libopencv-dev`，再重新运行 `cmake` 即可。)*

### 运行与截图

在 CLion 右上角把运行目标切换为 `step02_capture` 并点击运行（或在终端执行 `step02_capture.exe`）：

- 点击弹出的预览窗口使其获得焦点
- 按 **`S`** 或 **`空格`** 保存截图到 `output/capture_001.png`
- 按 **`Q`** 或 **`ESC`**（或点右上角 `X`）退出

## 第 3 步：Tesseract 识别单张图片（英文 + 数字）

为保证高性能，`step03_ocr` 采用 **C++ 进程内直接调用 `tesseract::TessBaseAPI`**（零临时文件、不启动外部进程，模型常驻内存，第 4 步可直接复用）。

### 准备步骤（只需做一次）

#### Windows + CLion（推荐 `vcpkg`）

1. **安装 `vcpkg` 并编译 Tesseract**（在 PowerShell 中执行，首次编译约 5~15 分钟）：
   ```powershell
   cd D:\
   git clone https://github.com/microsoft/vcpkg.git
   .\vcpkg\bootstrap-vcpkg.bat
   # 如果 Windows 用户名含中文，先临时把 TEMP/TMP 指到纯英文目录，避免 MSVC D8050 报错
   $env:TEMP = "D:\vcpkg\tmp"; $env:TMP = "D:\vcpkg\tmp"
   .\vcpkg\vcpkg.exe install 'tesseract[core]:x64-windows' --clean-buildtrees-after-build
   ```
2. **下载英文轻量模型 `eng.traineddata`**（约 4 MB，速度快）：  
   从 https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata 下载，保存到 `KOcr/tessdata/eng.traineddata`。
3. **在 CLion 中关联 `vcpkg`**：
   - 打开 `Settings -> Build, Execution, Deployment -> CMake`
   - 在 `CMake options` 里填入：
     ```text
     -DCMAKE_TOOLCHAIN_FILE=D:/vcpkg/scripts/buildsystems/vcpkg.cmake
     ```
   - 点 `OK` 后执行 `Tools -> CMake -> Reset Cache and Reload Project`，看到 `已找到 Tesseract，已启用 step03_ocr` 即成功（`vcpkg` 会自动把依赖 DLL 复制到输出目录，无需手动配 `PATH`）。

#### Linux / Ubuntu 虚拟机

```bash
sudo apt install -y libtesseract-dev tesseract-ocr-eng pkg-config
```

### 运行与测试

在 CLion 右上角切换为 **`step03_ocr`** 并点击运行：

- **不传参数（推荐首次运行）**：自动生成一张干净的白底黑字测试图 `output/sample_ocr.png` 并识别，同时打印模型加载耗时和单次识别耗时。
- **识别自己的图片**：传入图片路径即可，例如：
  ```powershell
  .\step03_ocr.exe output\capture_001.png
  ```

## 第 4 步：实时画面 + ROI 裁剪 + 预处理 + OCR

`step04_pipeline` 把前两步串成了完整链路，并加入了工业场景最常用的 4 个优化：

1. **ROI 裁剪**：只识别绿色框内的区域（支持启动传参 `x,y,w,h` 或按 `R` 用鼠标实时框选）。
2. **图像预处理**：灰度 → 小字自动放大 2 倍 → **深色背景自动反色**（兼容深色模式与黑底工控仪表盘）→ Otsu 二值化 → 四周加白边。
3. **定时抽帧 + 画面变化检测**：默认每 `500 ms` 检查一次，ROI 画面无变化直接跳过 OCR（几乎零 CPU 占用），识别文本未变化不重复刷屏。
4. **模型常驻内存**：Tesseract 只初始化一次，RTSP 模式下默认设置 `CAP_PROP_BUFFERSIZE = 1` 降低延迟。

### 运行方式

在 CLion 中点 `Tools -> CMake -> Reload CMake Project`，右上角切换为 **`step04_pipeline`** 并运行：

```powershell
# 1. 默认：抓取本机 Windows 屏幕，每 500ms 检测一次
.\step04_pipeline.exe

# 2. 指定输入源、固定 ROI（x,y,w,h）和间隔（毫秒）
.\step04_pipeline.exe 0 100,200,400,120 300
.\step04_pipeline.exe rtsp://127.0.0.1:18554/live/test 100,200,400,120

# 3. 单张图片快速测试（不弹窗，直接打印识别结果）
.\step04_pipeline.exe output\capture_001.png 100,200,400,120
```

### 预览窗口快捷键（先点击窗口获得焦点）

- **`R`**：用鼠标重新框选 ROI 区域（拖完按回车确认，按 `C` 取消），终端会打印 `x,y,w,h` 坐标。
- **`空格`**：忽略间隔与变化检测，立刻强制识别一次。
- **`S`**：同时保存当前原图（`output/frame_001.png`）和预处理后的 ROI 图（`output/roi_001.png`），方便排查识别不准的问题。
- **`Q` / `ESC` / 点 `X`**：退出。
