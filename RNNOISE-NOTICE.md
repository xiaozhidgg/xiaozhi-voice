# RNNoise 原生库来源与重建

## 来源与再分发

- [Xiph.Org RNNoise v0.1.1](https://github.com/xiph/rnnoise/tree/6cbfd53eb348a8d394e0757b4025c6ded34eb2b6)，固定提交 `6cbfd53eb348a8d394e0757b4025c6ded34eb2b6`。选择此版是因为默认模型与 C 源码一起发布，不需要另外下载权重。四个平台均由同一份未修改的上游代码编译，编译单元对应上游 `Makefile.am` 中的 `librnnoise_la_SOURCES`。
- [提交源码归档](https://codeload.github.com/xiph/rnnoise/tar.gz/6cbfd53eb348a8d394e0757b4025c6ded34eb2b6) SHA-256：`5900832175a507e1ee5d4d596ff2c2b3a4eb66c59d2a12d33095c79e673e953d`。首次构建另与[该提交的 Git 树](https://api.github.com/repos/xiph/rnnoise/git/trees/6cbfd53eb348a8d394e0757b4025c6ded34eb2b6?recursive=1)逐一核对了 C 文件、头文件和 COPYING 的 Git blob ID。
- 内置模型 `src/rnn_data.c` SHA-256：`7b90ed18f065a34597d80b4c00e140a7c5eb6380ef8c9c6bf265384c944ae708`。
- RNNoise 的 `COPYING` 为 BSD-3-Clause，原文保存在 [LICENSE.txt](audio/src/main/resources/xiaozhi/rnnoise/LICENSE.txt)；[THIRD-PARTY.txt](audio/src/main/resources/xiaozhi/rnnoise/THIRD-PARTY.txt) 包含源文件级 BSD 条款与工具链运行库声明。**再分发二进制时请同时保留这两份文本**。项目自身的许可证不取代这些条款。

## 资源与接口

资源根目录：`audio/src/main/resources/xiaozhi/rnnoise/`。

| 相对路径 | 编译目标 | SHA-256 |
| --- | --- | --- |
| `windows-x64/rnnoise.dll` | Windows x64，系统 UCRT / KERNEL32 | `399ccfdedd66137dfe1e87f83be2450601756ad4587714d935900fac2eaee676` |
| `linux-x64/librnnoise.so` | x86_64，glibc 2.17 | `d48956ace3b6389216c409508bfe5dd503ebf0fa639472bb67d7be7c70e6ea52` |
| `macos-x64/librnnoise.dylib` | macOS 11.0，Intel | `62c32f3aff1d8ee7e747ffa04d350aa54f7f98ad02492c26e1ec79fcb4c289f3` |
| `macos-arm64/librnnoise.dylib` | macOS 11.0，Apple Silicon | `fb8bd9bc058c684025d405c9e6a58511e12ca8c9594b71fe04d220e76a9e359e` |

使用标准 C ABI（Windows cdecl），无需 JNI 包装。每条流独立持有 `rnnoise_create(NULL)` 创建的状态，用完调用 `rnnoise_destroy(state)`；首次推理应串行初始化上游共享 FFT 表。`rnnoise_process_frame(state, out, in)` 每次读写 480 个单声道、48 kHz、PCM16 幅度的 float，返回 float 语音概率，算法引入一帧（10 ms）延迟。可用 `rnnoise_get_frame_size()` 校验帧长。仅使用默认模型。

## 可复现构建（从仓库根目录运行）

需要 Python 3.12+、curl（在线取源码时）和 Zig 0.14.1。使用 [Zig 官方分发索引](https://ziglang.org/download/index.json) 核验编译器压缩包后再解压。此次在 Windows x64 使用 [zig-x86_64-windows-0.14.1.zip](https://ziglang.org/download/0.14.1/zig-x86_64-windows-0.14.1.zip)，实际从[官方列表](https://ziglang.org/download/community-mirrors.txt)中的 zig.linus.dev 镜像获取，解压前核对官方 SHA-256：`554f5378228923ffd558eac35e21af020c73789d87afeabf4bfd16f2e6feed2c`。无需全局安装；下例假定解压到 `tools/rnnoise/build/`。

~~~sh
# 校验源码哈希、解压、编译、逐字节比较现有四个平台资源；默认不覆盖。
python tools/rnnoise/build.py --zig tools/rnnoise/build/zig-x86_64-windows-0.14.1/zig.exe
# 在目标机器上测试本机库，仅处理内存中合成的 20 帧信号。
python tools/rnnoise/smoke.py
~~~

可传 `--archive <本地源码.tar.gz>` 完全离线构建，或用 `--target windows-x64` 等只构建指定平台。仅显式传入 `--install` 时以新产物替换资源；变更后同步核对哈希和许可。工具脚本独立于游戏运行与 Gradle 构建。若归档哈希不符，先核对上游提交及归档变化，勿跳过检查。

上游 `src/rnn.c` 对未知激活函数的异常分支会触发 Clang 空指针解引用警告；内置模型各层只使用已处理的 TANH、RELU、SIGMOID。初次打包在 Windows x64 验证了实际加载、处理及销毁；Linux、macOS 仅交叉编译并核对架构和导出符号，仍需在相应系统运行冒烟测试。
