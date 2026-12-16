# 第三方说明

## Sharjeck Wake Bridge

原厂灵犀唤醒绑定所需的 AIDL 接口和短提示音实现来自
[Sharjeck Wake Bridge](https://github.com/KingingWang/sharjeck-wake-bridge)，
其公开版本采用 Apache License 2.0。
本项目没有带入 sherpa-onnx、KWS 模型或夏杰 VoicePlus AAR。

Apache License 2.0 全文见 `licenses/Apache-2.0.txt`。

## 夏杰语音

项目通过 Android 公共 Intent、SpeechRecognizer 和已安装应用公开的接口与夏杰协作，
不包含夏杰 APK、反编译代码、原始接口 PDF 或其他专有二进制。夏杰本身不是本项目
的开源组件，其可用性和许可由原应用决定。

## 免登录信息接口

本项目可直接请求以下公开服务；仓库不包含它们的数据、密钥或客户端 SDK：

- Open-Meteo 天气 API。天气数据按 CC BY 4.0 提供；免费开放档仅限非商业使用，商业部署须按
  Open-Meteo 官方条款选择付费方案。
- wttr.in，作为天气备用接口。社区服务，不提供可用性保证。
- ipwho.is 与 GeoJS，用于粗略 IP 定位；位置只保留到小数点后两位且不落盘。
- 中国新闻网公开 RSS，用于读取最新新闻标题、发布时间和链接；本项目不转载新闻正文。

这些服务的名称、商标、数据和内容归各自权利人所有。接口可用性、频率限制和使用条款可能变化，
部署前应再次核对官方说明。
