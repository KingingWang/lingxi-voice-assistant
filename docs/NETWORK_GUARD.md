# Wi-Fi / 蓝牙常开守护

本项目面向老人，Wi-Fi 与蓝牙必须始终开启。任何模型、MCP 工具、屏幕操作或夏杰原文回灌都不得关闭它们。保护分为三层，彼此独立：

## 第一层：命令过滤

`CommandSafety` 在文本到达夏杰之前拦截关闭/断开/禁用 Wi-Fi、WLAN、无线网络、蓝牙、飞行模式的命令，以及恢复出厂、系统重置、清除全部数据等破坏性命令。过滤在归一化文本上进行（小写、去空白与标点），因此“关 闭 WiFi”这类变体同样会被拦截。

“不要关闭 Wi-Fi”“别断开蓝牙”这类否定表达会被识别为保持开启的请求，不会被误杀。该过滤器同时用于：

- 模型发起的 `sharjeck_execute`；
- API 故障时把用户原话回灌夏杰的兜底路径；
- MCP 工具和屏幕操作中出现的文本。

## 第二层：应用内恢复

`WakeService` 启动 `wake/NetworkGuard`，监听广播并定期读取 `WifiManager` 与 `BluetoothAdapter` 状态，发现关闭尝试恢复。应用进程被杀后这一层失效，因此需要第三层。

## 第三层：独立 Root 守护

`device/lingxi-network-guard` 由 init 在 `late_start` 阶段以 root 身份启动，每 2 秒检查一次：

```sh
settings get global wifi_on
settings get global bluetooth_on
```

发现为 `0` 时仅执行 `svc wifi enable` 与 `svc bluetooth enable`。脚本忽略所有参数，不存在关闭分支，无法被用作关闭通道。`device/lingxi_network_guard.rc` 是对应的 init 配置。

## 安装

```bash
adb push device/lingxi-network-guard /vendor/bin/lingxi-network-guard
adb push device/lingxi_network_guard.rc /vendor/etc/init/lingxi_network_guard.rc
adb shell 'chown root:root /vendor/bin/lingxi-network-guard /vendor/etc/init/lingxi_network_guard.rc; chmod 755 /vendor/bin/lingxi-network-guard; chmod 644 /vendor/etc/init/lingxi_network_guard.rc'
adb shell setprop ctl.start lingxi_network_guard
```

## 验证

```bash
adb shell getprop init.svc.lingxi_network_guard   # 期望 running
adb shell settings get global wifi_on             # 期望 1
adb shell settings get global bluetooth_on        # 期望 1
```

手工关闭测试仅用于验证恢复能力，验证后必须确认两项都回到 `1`。
