# B9X 融合设备中心 (`com.pomelo.b9xfusion`)

[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-red.svg)](LICENSE)

将飞智 B9X 半导体制冷散热器原生接入小米 HyperOS 融合设备中心的 LSPosed 模块（基于 Hook `com.milink.service` 实现，无需安装第三方控制 App）。

## 效果预览

<p align="left">
  <img src="docs/preview-card.jpg" width="260" alt="融合设备中心卡片" />
  <img src="docs/preview-dialog.png" width="260" alt="B9X 控制弹窗" />
</p>

## 主要功能

- **原生设备卡片**：在 HyperOS 融合设备中心展示 B9X 卡片，显示实时温度、当前功率与连接状态。
- **控制弹窗**：点击卡片打开原生风格控制面板（支持横屏滚动），支持：
  - 制冷总开关
  - 智能变频（静音档 / 极寒档）
  - 手动功率无级调节与记忆
  - 灯效模式切换与超频开关记忆
- **稳定保活架构**：BLE GATT 连接托管于系统常驻进程 `com.milink.service:subSystemHealth`，与界面进程 `:ui` 通过同 UID 广播通信，切换或清理后台游戏时不断连。
- **极低占用**：安装包约 `640 KB`，不启动独立常驻进程。

## 使用方法

1. 前往 [Releases](https://github.com/Rainpomelo/b9x-fusion/releases) 下载最新版 APK 并安装。
2. 在 LSPosed 中启用模块，作用域勾选 **小米互联通信服务**（`com.milink.service`）。
3. 强行停止或重启一次 `com.milink.service`（或重启手机）。
4. 打开系统「融合设备中心」，靠近散热器即可自动识别并控制。

## 从源码构建

依赖：Android SDK（`aapt2` / `d8` / `zipalign` / `apksigner` + `android.jar`）、JDK 11+、ADB。

```powershell
# 自动探测 SDK 与 JDK，并安装到默认已连接的 ADB 设备
pwsh -File .\build_and_install.ps1

# 指定设备序列号或无线 ADB 地址
pwsh -File .\build_and_install.ps1 -Device 192.168.x.x:5555
```

## 目录说明

- `src/com/pomelo/b9xfusion/B9xFusionHook.java`：Xposed 入口，区分 `:ui` 与 `:subSystemHealth` 进程初始化
- `src/com/pomelo/b9xfusion/B9xDaemonHost.java`：`:subSystemHealth` BLE 宿主与进程间指令/状态同步
- `src/com/pomelo/b9xfusion/B9xBleController.java`：飞智 B9X BLE 扫描、连接与防闪烁状态锁控制
- `src/com/pomelo/b9xfusion/B9xDetailDialog.java`：融合设备中心控制弹窗 UI
- `src/com/pomelo/b9xfusion/MilinkDeviceHook.java`：融合设备中心卡片列表与交互 Hook
- `provided/`：编译期 Xposed API 存根（打包时不会打入 `classes.dex`）

## 注意事项

本模块仅针对 HyperOS `com.milink.service` 与飞智 B9X 协议实测适配，不同系统版本升级融合设备中心后可能需要同步调整 Hook 点。

## 许可协议

本项目采用 [MIT + No Capture License (MITNC-1.1)](LICENSE)（Source-Available，非 OSI 开源）。
