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
