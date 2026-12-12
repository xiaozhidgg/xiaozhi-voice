# SpeexDSP 普通降噪：来源、接口与重建

## 来源与再分发

- [Xiph.Org SpeexDSP 1.2.1](https://github.com/xiph/speexdsp/tree/1b28a0f61bc31162979e1f26f3981fc3637095c8)，[发行标签 SpeexDSP-1.2.1](https://api.github.com/repos/xiph/speexdsp/git/tags/e762196693c487249d7061081915c8eaf7511f4f) 对应提交 `1b28a0f61bc31162979e1f26f3981fc3637095c8`。
- [固定提交的源码归档](https://codeload.github.com/xiph/speexdsp/tar.gz/1b28a0f61bc31162979e1f26f3981fc3637095c8) SHA-256：`59a53188f6d6ca2b48752f533523986a0604d2526eb50789b8fb09aa6b12645f`。打包时核对了归档中 155 个普通文件与[上游 Git 树](https://api.github.com/repos/xiph/speexdsp/git/trees/1b28a0f61bc31162979e1f26f3981fc3637095c8?recursive=1)的 blob ID。重建脚本在解压前检查归档哈希。
- **分发二进制时一并保留** [LICENSE.txt](audio/src/main/resources/xiaozhi/speexdsp/LICENSE.txt)（上游 BSD 三条款 COPYING 原文）和 [THIRD-PARTY.txt](audio/src/main/resources/xiaozhi/speexdsp/THIRD-PARTY.txt)（所用四个 C 文件、九个上游头文件的原始声明，OggVorbis / libogg 条款，以及 Zig、MinGW-w64、musl 和 fdlibm 声明）。项目自身许可不取代这些条款。重建时同时核对 COPYING 和逐文件声明。

## 构建范围

[构建脚本](tools/speexdsp/build.py) 使用浮点 SmallFT 后端（`FLOATING_POINT`、`USE_SMALLFT`），只编译上游 `libspeexdsp/` 内未修改的 `preprocess.c`、`filterbank.c`、`fftwrap.c`、`smallft.c` 及脚本内的 C 包装层。脚本在临时目录用上游模板生成标准定宽整数类型配置，不在项目中复制头文件。

预处理器即使未开启回声消除，也会在链接时引用 `speex_echo_get_residual`。包装层将回声状态固定为 NULL，并在内部提供零残差实现以满足链接；此分支正常处理时不执行。没有编入 MDF 回声消除器、重采样、抖动缓冲等模块。只开启降噪，`SPEEX_PREPROCESS_SET_NOISE_SUPPRESS` 设为 **−12 dB**（抑制上限，并非对所有输入固定衰减）；AGC、去混响关闭。VAD 默认为关闭，创建时用 GET_VAD 核实，避免此版本即使调用 SET_VAD(0) 也打印警告。

## 接口与延迟

标准 C ABI（Windows cdecl），每条流持有独立状态，同一状态按时间顺序串行处理。

~~~c
void *xz_create(void);
void xz_process(void *state, short *pcm);
void xz_destroy(void *state);
~~~

- `xz_create` 返回状态指针；返回 NULL 时不要使用。结束后调用 `xz_destroy` 释放一次。
- `xz_process` 每次原地读写一帧 **48 kHz、单声道、有符号 PCM16、480 个样本（960 字节）**，无返回值，不产生 VAD 判定。
- 960 点分析窗、480 点步长，算法延迟 **480 个样本（10 ms）**，不含调用方的分帧与队列等待。需保留最后一帧时，在销毁状态前额外处理一帧全零输入并取其输出。

## 资源清单

根目录：`audio/src/main/resources/xiaozhi/speexdsp/`。

| 相对路径 | 目标 | SHA-256 |
| --- | --- | --- |
| `windows-x64/speexdsp.dll` | Windows x64，系统 UCRT / KERNEL32 | `8bae9a2d52526ef77ca8f15a1955242ad4850963f1f30728946f1bd3f38289ce` |
| `linux-x64/libspeexdsp.so` | x86_64，glibc 2.17 | `1630c71c9b59a25b129fd6410e33e9136b29e014a4605a41b3c89ae9965e99ac` |
| `macos-x64/libspeexdsp.dylib` | macOS 11.0，Intel | `84a3062ed2e09257c20e0b8a518de15956e85c3563a48e55531a64c402ef150c` |
| `macos-arm64/libspeexdsp.dylib` | macOS 11.0，Apple Silicon | `af127de959477c25d0ddc7f58eace0b4a116cce6c96dc04c5347b391dd836a7f` |

## 重建与验证

需要 Python 3.12+、Zig 0.14.1，在线下载源码时另需 curl。首次构建在 Windows x64 上使用 [Zig 0.14.1 Windows x64](https://ziglang.org/download/0.14.1/zig-x86_64-windows-0.14.1.zip)，从[官方镜像列表](https://ziglang.org/download/community-mirrors.txt)中的 zig.linus.dev 获取，解压前核对[官方索引](https://ziglang.org/download/index.json) SHA-256：`554f5378228923ffd558eac35e21af020c73789d87afeabf4bfd16f2e6feed2c`。

从仓库根目录执行（下例假设 Zig 在 PATH 上，可用 `--zig <路径>` 指定已核验的程序）：

~~~sh
# 在线获取固定源包，重建四个平台并与现有资源逐字节比较；默认不覆盖。
python tools/speexdsp/build.py
# 仅重建指定平台，也可以用已下载的源码归档离线构建。
python tools/speexdsp/build.py --archive source.tar.gz --target windows-x64
# 在对应操作系统测试已安装库，不需要 Zig、源码或网络。
python tools/speexdsp/build.py --smoke windows-x64
~~~

只有指定 `--install` 才会覆盖所选平台的资源。更新后应同步核对许可、哈希与导出。脚本独立于 Gradle 和游戏运行时。

首次打包已核对四个平台的架构和三个 C 函数导出（Mach-O 的函数名带前导下划线，另有链接器元数据）。Windows x64 实际加载 DLL，静音测试通过；单脉冲位于输入样本 2047，输出峰值位于样本 2527（均从 0 计）。Linux 和 macOS 仅做交叉编译与静态检查，可在相应系统运行 `--smoke linux-x64`、`--smoke macos-x64` 或 `--smoke macos-arm64`。
