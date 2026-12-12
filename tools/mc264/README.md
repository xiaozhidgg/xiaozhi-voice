# 小志语音 · Minecraft Java 26.4

在仓库根目录运行，Windows、Python 3.11+、curl.exe、JDK 25（设置 JAVA25_HOME 或 JAVA_HOME，或将 javac 25 加入 PATH）。

```sh
python tools/mc264/build.py --prepare
python tools/mc264/verify.py
```

第一次使用 --prepare 根据官方发行索引下载并校验依赖；缓存完整后直接运行 python tools/mc264/build.py。可跟单个加载器名 fabric、forge 或 neoforge 仅构建该平台；全量构建才会刷新 SHA256SUMS.txt 并适用于三包验证。输出目录 build/port264/dist/，不需要额外混淆或重映射。保留旧版 Gradle 构建矩阵不变。

- Fabric Loader 0.20.1，需另装 Fabric API 0.169.3+26.4。
- Forge 26.4-67.0.4。
- NeoForge 26.4.0.23-beta。

客户端和服务端按各自加载器选择一个包，建议两端使用相同加载器。配置目录和网络命名空间沿用 xiaozhi-voice，Forge 与 NeoForge 的 FML ID 为 xiaozhi_voice。默认语音端口为 UDP 24454。

共享接口的 API 迁移在 build.py 的 adapt() 中进行，生成源码仅保存在 build/port264/generated 中。更改共享屏幕、按键、权限或 JNI 源码时，复核对应的替换规则。26.4 专用实现位于各模块 src/26_4。新客户端基于 SDL，使用 GUI 提取阶段绘制 HUD；头顶气泡使用相机投影和视觉射线判断遮挡，和旧版逐像素深度测试略有差异。
