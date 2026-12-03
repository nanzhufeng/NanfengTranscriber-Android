# v0.14.26 发布核验

正式包 `com.nanzhufeng.transcriber`，版本代码 41。APK SHA-256 为 `3a5c84944c6aa6b2339a5c9be1e47278d75e3c3a082447d66170a11e12161abd`，签名证书 SHA-256 为 `ee95f8d726b8fb85f15d0eb26d385505cb20a22cf1d749ec3e4327d7ee783174`。

- 2026-11-14 的 Release 构建、Lint 和 120 项 JVM 测试通过。正式包在 OPPO 保数据覆盖后回拉比对一致。
- 2026-12-03 发布前核对了 135 个冻结的源码、测试和构建文件，重新运行 120 项 JVM 测试和 Lint，并复验 APK 签名。README 截图来自同一 APK 在 API 35 隔离模拟器上的实际运行。
- 原上传超时任务的真实云端恢复待复验。隔离回归覆盖凭证重试、失败后保留已完成文字以及续跑剩余分段。

2026-12-03 已公开发布为最新正式版。标签指向 `cd9482f5a3c25414acf755dc411e9b369d4fa770`，标签内 135 个文件与冻结清单逐项一致。公开下载返回 HTTP 200，APK 共 106,966,985 字节，与已验签的冻结文件逐字节相同。[GitHub Release](https://github.com/nanzhufeng/NanfengTranscriber-Android/releases/tag/v0.14.26)
