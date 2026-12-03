# 南枫转写 Android

音频、视频转写、正文保存与多格式导出。

维护入口：[合同唯一索引](docs/contracts-index.md)。当前能力与未验收边界见 [项目状态](docs/PROJECT_STATUS.md)，模型预设和接口测试不代表真实云端服务已验收。

## 下载

[下载正式版 v0.14.26](https://github.com/nanzhufeng/NanfengTranscriber-Android/releases/tag/v0.14.26)

安装包：`nanfeng-transcriber-android-v0.14.26.apk`（本地构建名：`南枫转写.apk`），正式同签名包可保数据覆盖升级。

## 功能

- 本地标准 SenseVoice、高精度 Qwen Audio 文件转写、低成本 Paraformer 三种模式。
- 后台顺序转写、已保存断点恢复；灵动岛在内屏、外屏和横屏统一顶部居中，点击展开详情。置顶需在设置“灵动岛”打开系统无障碍页，手动启用“南枫转写灵动岛置顶”；未开启时使用状态栏下方普通悬浮窗。
- 按完整文件保存历史、调用记录与费用估算。
- 转写正文支持编辑并明确保存，新任务可按选定格式自动导出一次；支持 TXT、MD、SRT、DOCX 手动导出。

## 界面预览

API 35 独立模拟器，1140 × 2616 / 442dpi，正式 v0.14.26 安装包实际运行截图。使用独立模拟器的空白数据。

<table>
  <tr>
    <td align="center"><img src="docs/qa/readme-v0.14.26/home.png" width="260" alt="首页与转写入口"><br><sub>首页</sub></td>
    <td align="center"><img src="docs/qa/readme-v0.14.26/history.png" width="260" alt="历史与导出"><br><sub>历史</sub></td>
    <td align="center"><img src="docs/qa/readme-v0.14.26/settings.png" width="260" alt="设置与皮肤选择"><br><sub>设置</sub></td>
  </tr>
</table>
