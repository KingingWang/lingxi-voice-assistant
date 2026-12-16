# Design

## Source of truth

Active · 2026-12-16 · Android TV。依据 [产品约束](README.md)、[启动页](app/src/main/java/app/lingxi/assistant/MainActivity.java)、[家人设置](app/src/main/java/app/lingxi/assistant/ui/SettingsView.java)、[电视图标](app/src/main/res/drawable/ic_banner.xml) 和 [主题](app/src/main/res/values/styles.xml)。没有目标盒子实拍，以下尺寸为设计起点。

## Brand

亲切、安静、诚实。沿用原来的麦克风与青绿色。把未验证和失败分开，不靠装饰、动画或技术参数建立信任。

## Product goals

让老人能说、能停、知道下一步；让家属能定位故障。看电视时不弹主界面，不加悬浮窗。

## Personas and jobs

老人坐在电视前用语音与五向遥控器；家属偶尔设置服务、检查权限、管理偏好。

## Information architecture

首页：可用状态、唤醒词、例句、试说、检查设备、家人设置。自检区分必需与可选能力；家人设置容纳模型、扩展、屏幕授权、常用别名和记忆管理。返回恢复原入口。

## Design principles

一个状态一个明确动作。日用不展示密钥、JSON 或原始错误。保存、连接与实际完成是不同结果。

## Visual language

深蓝底、近白字、青绿强调；参考 32sp 标题、24sp 操作、20sp 辅助字。采用 8dp 间隔、圆角与强焦点轮廓，避免悬浮阴影和闪烁。

## Components

由现有 Android 资源与复用的 View 工厂管理颜色、尺寸和焦点状态。状态文案、操作按钮、带标签输入、确认框各有单一职责。

## Accessibility

普通文字对比度目标 4.5:1；状态不能仅靠颜色。五向键与返回可达所有操作，危险确认默认取消，录音权限拒绝后可浏览帮助。

## Responsive behavior

横屏保留边缘安全区，720p、1080p、1.3 倍字体下允许换行滚动。不要依赖触摸、悬停或固定像素。

## Interaction states

缺权限时提供授权操作；模型未配置仍可基础控制。验证中禁止重复提交，失败保留可用配置，慢任务至多提示一次，新唤醒停止旧反馈。

全程看图默认关闭，旧版按需授权不能代替新授权。开关与自检说明须明确：真实唤醒在识别期间可预采集，每次助手模型请求都尝试发送最新画面和可点击节点；敏感页面或截图失败时不提供屏幕操作。试说和连接测试不发送画面。

## Content voice

简短中文，一句原因、一个下一步。只发出指令时不说“已完成”。不要在通知、日志中重述家庭对话。

## Implementation constraints

Java 8、系统 View、Android 9 目标盒。自检不发送个人数据或触发设备控制。变更须经过 JVM、lint 和构建检查。

## Open questions

- [ ] 设备验收负责人：三米外文字和焦点是否清楚？校准字号及边距。
- [ ] 固件验收负责人：识别和播报失败时有无厂商提示？避免重复反馈。
