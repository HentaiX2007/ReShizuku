# ReShizuku

Shizuku 的社区分支：完整适配 **Android 17（API 37）**，并加入自动启动恢复、分屏无线配对、多用户/分身支持。

基于 [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)（by Rikka，Apache 2.0）。

[![Latest Release](https://img.shields.io/github/v/release/HentaiX2007/ReShizuku)](https://github.com/HentaiX2007/ReShizuku/releases)

---

## 下载

**<https://github.com/HentaiX2007/ReShizuku/releases>**

- 需要 Android 7.0（API 24）及以上，Android 17 完整适配
- 包名 `moe.remixqq.shizuku`，应用名 **ReShizuku**
- ⚠ 与官方签名的 Shizuku **不能共存**：两者声明同名权限，同时安装会失败

## 它是什么

Shizuku 让应用以 root 或 shell（ADB）权限调用系统 API：由一个以 root/ADB 运行的轻量服务端代理
系统 API 调用，客户端应用拿到服务端 binder 后即可使用高权限接口，几乎等同于直接调用系统 API。
详细原理见[上游文档](https://github.com/RikkaApps/Shizuku#how-does-shizuku-work)。

ReShizuku 沿用同一套协议，**第三方客户端应用无需任何修改**。

## 本次分支的主要更新

### Android 17（API 37）适配

- 修复「已授权 0 个应用」/ 应用列表无法加载
  （`IPackageManager.getInstalledPackages` 返回类型由 `ParceledListSlice` 变为 `PackageInfoList`）
- 修复启动时客户端收不到 binder、多用户枚举失败（`IUserManager.getUsers` 签名变更）
- 无线调试开关在 Android 17 上不再崩溃（`MANAGE_DEBUGGING` 权限限制，自动降级为手动引导）
- 授权状态修复：`shizuku.json` 已有授权不被覆盖、请求方进程退出也保存授权结果、
  新装应用不消失、授权计数实时刷新
- 管理器 APK 更新后服务端自动重载新代码

### 新功能（默认关闭，在设置页开启）

| 功能 | 说明 |
| --- | --- |
| 自启动 / 自动恢复 | 开机通过无线调试自启；Wi-Fi 恢复或服务意外退出后自动重拉；可选看门狗静默守护。手动停止服务后绝不自动拉起 |
| 分屏无线 ADB 配对 | 内置数字键盘输入配对码，设置页在旁边打开（Android 12L+） |
| 多用户 / 分身 | 支持从非主用户启动使用；分身、私密空间中的应用也可请求授权，弹窗标注来源用户 |

## 使用

1. 安装 APK，打开后选择启动方式：
   - **Root**：设备已 root 时直接启动；
   - **无线调试**：Android 11+ 可在设备本地完成配对并启动（无需电脑）；
   - **ADB**：在电脑上执行首页「使用 ADB 启动」卡片里**一键复制的命令**
     （形如 `adb shell /data/app/…/lib/arm64/libshizuku.so`，具体路径随安装变化，以复制到的为准）。
2. 服务运行后，首页可管理**已授权的应用**，终端可使用 `rish`。
3. 文档站点：<https://shizuku.remixqq.moe>（建设中，App 内帮助链接已指向此处）

## 兼容性说明

- 权限名 `moe.shizuku.manager.permission.API_V23`、binder 协议等常量与上游一致，
  **所有使用 Shizuku API 的客户端应用无需改动**；
- 服务端配置存放在 `/data/user_de/0/com.android.shell/shizuku.json`，与管理器包名无关，授权记录不会因换包名丢失；
- 客户端开发文档见 [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API)（源码已内置于本仓库 `api/`）。

## 从源码构建

环境要求：

- JDK 21
- Android SDK Platform **37.0**（`platforms;android-37.0`）、build-tools 36、NDK 29、CMake 3.31
- Gradle 8.14 / AGP 8.10.1（wrapper 自带）

```bash
git clone https://github.com/HentaiX2007/ReShizuku.git
cd ReShizuku
./gradlew :manager:assembleRelease   # 产物在 out/apk/reshizuku-v<版本>-release.apk
```

注意：

- `api/` 目录已内置于仓库，**无需** `git submodule update`；
- Windows 下项目路径含中文时 AGP/AIDL 会报错。`android.overridePathCheck=true` 已内置，
  但仍建议在纯 ASCII 路径构建（例如用目录联接 `mklink /J C:\build\reshizuku <项目路径>`）；
- 发布签名：在项目根目录创建 `signing.properties`（`KEYSTORE_FILE` 等），否则使用 debug 签名。

## 许可与致谢

代码基于 **Apache 2.0** 许可（见 [LICENSE](LICENSE)），版权归上游 Shizuku 及其贡献者所有。

按上游许可的附加条款：

* 禁止使用 `manager/src/main/res/mipmap*/ic_launcher*.png` 图标文件（除非用于展示 Shizuku 本身）；
* 禁止以 `Shizuku` 作为应用名、禁止使用 `moe.shizuku.privileged.api` 作为 application id、
  禁止声明 `moe.shizuku.manager.permission.*` 权限。

（后一条针对第三方应用的仿冒行为；本 fork 作为管理器必须声明 `API_V23` 权限以维持客户端兼容，
  应用名、图标、包名均已更换为 ReShizuku / `moe.remixqq.shizuku`。）

特别感谢：

- [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) — 上游项目与 Rikka
- [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API) — 客户端 API 与 `rish`
- 所有被采纳 PR 的贡献者：[#2717](https://github.com/RikkaApps/Shizuku/pull/2717)、
  [#2797](https://github.com/RikkaApps/Shizuku/pull/2797)、[#2562](https://github.com/RikkaApps/Shizuku/pull/2562)、
  [#2880](https://github.com/RikkaApps/Shizuku/pull/2880)、[#2882](https://github.com/RikkaApps/Shizuku/pull/2882)、
  [#2883](https://github.com/RikkaApps/Shizuku/pull/2883)、[#2673](https://github.com/RikkaApps/Shizuku/pull/2673)、
  [#2872](https://github.com/RikkaApps/Shizuku/pull/2872)、[#1945](https://github.com/RikkaApps/Shizuku/pull/1945)、
  [#2853](https://github.com/RikkaApps/Shizuku/pull/2853)、[#2689](https://github.com/RikkaApps/Shizuku/pull/2689)、
  [#2726](https://github.com/RikkaApps/Shizuku/pull/2726)、[#2630](https://github.com/RikkaApps/Shizuku/pull/2630) 等

## 反馈

- Issue：<https://github.com/HentaiX2007/ReShizuku/issues>
