# ReShizuku

**简体中文** | [English](#english)

Shizuku 的社区分支：完整适配 **Android 17（API 37）**，并加入自动启动恢复、分屏无线配对、多用户/分身支持。

基于 [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)（by Rikka，Apache 2.0）。

[![Latest Release](https://img.shields.io/github/v/release/HentaiX2007/ReShizuku)](https://github.com/HentaiX2007/ReShizuku/releases)

---

## 下载

**<https://github.com/HentaiX2007/ReShizuku/releases>**

- 需要 Android 7.0（API 24）及以上，Android 17 完整适配
- 包名 `moe.remixqq.shizuku`，应用名 **ReShizuku**
- ⚠ 与官方签名的 Shizuku **不能共存**：两者声明同名权限，同时安装会失败

各版本更新内容见 [Releases](https://github.com/HentaiX2007/ReShizuku/releases)。

## 它是什么

ReShizuku（Shizuku）让应用以 **root 或 shell（ADB）权限**调用 Android 系统 API，
无需为每个功能拼装 `su` 命令行。对开发者而言，使用体验和直接调用系统 API 几乎没有区别。

## 工作原理

### 为什么不用 su shell

开发需要 root 权限的功能时，最常见的做法是在 `su` shell 里执行命令（例如用 `pm enable/disable`
控制组件）。这种方式缺点很明显：

1. **非常慢**——每次调用都要创建新进程；
2. 需要解析命令行输出文本，**极不可靠**；
3. 能做的事受限于命令行工具暴露的功能；
4. 即使 ADB 权限已经足够，应用仍然被要求 root。

Shizuku 用完全不同的思路解决这个问题：**直接调用系统 API**。

### 系统 API 的本质是 Binder IPC

以 `PackageManager#getInstalledPackages()` 为例：它并不是一个本地函数，而是应用进程与
**系统服务进程（system_server）** 之间的一次跨进程通信（IPC），Android 用 **Binder** 承载这类调用。

Binder 的关键特性是：**服务端能拿到调用方的 uid 与 pid**，system_server 正是据此检查调用方
是否持有相应权限。每个管理器 API 背后都有一个系统服务（如 `PackageManager` 对应
`PackageManagerService`），应用只要持有该服务的 binder 就能与它通信——应用进程启动时，
系统已经把这些 binder 分发下来了。

### Shizuku 的做法：以高权限身份代理调用

1. 先用 root 或 ADB 启动一个常驻进程 **Shizuku server**（以 root / shell 身份运行，天然拥有更高权限）；
2. 应用启动时，server 把自己的 **binder** 推送给应用
   （客户端侧的 [`rikka.shizuku.ShizukuProvider`](api/provider/src/main/java/rikka/shizuku/ShizukuProvider.java)）；
3. 应用把系统服务调用交给 Shizuku server **代理**：server 以 shell/root 身份转发给 system_server，
   再把结果返回应用；
4. Binder 报告的调用方身份是 shell/root，高权限检查因此得以通过。

代理的核心实现在 [`Service#transactRemote`](api/server-shared/src/main/java/rikka/shizuku/server/Service.java)
（服务端转发）与 [`ShizukuBinderWrapper`](api/api/src/main/java/rikka/shizuku/ShizukuBinderWrapper.java)
（客户端把普通 binder 调用透明转成 `transactRemote`）。

### 权限控制

谁能使用这套能力由管理器与服务端统一控制：客户端应用声明
`moe.shizuku.manager.permission.API_V23`，由管理器授权、服务端记录（`shizuku.json`）并强制生效。
授权后应用即可像调用普通系统 API 一样使用高权限接口；`UserService` 机制还允许应用把自己的代码
跑在 server 的身份下。

ReShizuku 沿用同一套协议，**第三方客户端应用无需任何修改**。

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

---

<a id="english"></a>

# ReShizuku — English

[[简体中文](#reshizuku)]

Community fork of Shizuku: complete **Android 17 (API 37)** support, plus auto start & resume,
split-screen wireless pairing, and multi-user / clone-profile support.

Based on [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) by Rikka (Apache 2.0).

[![Latest Release](https://img.shields.io/github/v/release/HentaiX2007/ReShizuku)](https://github.com/HentaiX2007/ReShizuku/releases)

## Download

**<https://github.com/HentaiX2007/ReShizuku/releases>**

- Requires Android 7.0 (API 24) or newer; fully adapted to Android 17
- Package id `moe.remixqq.shizuku`, app name **ReShizuku**
- ⚠ Cannot be installed alongside official Shizuku: both declare the same permission, so installing both fails

Per-release changelogs live in [Releases](https://github.com/HentaiX2007/ReShizuku/releases).

## What it is

ReShizuku (Shizuku) lets apps call Android system APIs with **root or shell (ADB) privileges**,
instead of shelling out to `su` for every feature. For developers, using it feels almost identical
to calling system APIs directly.

## How it works

### Why not a su shell

When a feature needs root, the usual approach is running commands in a `su` shell
(for example toggling components with `pm enable/disable`). The drawbacks are obvious:

1. **Very slow** — every call spawns a new process;
2. Command output has to be parsed as text, which is **extremely unreliable**;
3. Capabilities are limited to what the command-line tools expose;
4. Even when ADB privileges would be enough, the app still demands root.

Shizuku solves this in a completely different way: **call system APIs directly**.

### System APIs are Binder IPC

Take `PackageManager#getInstalledPackages()`: it is not a local function, but an inter-process
call (IPC) between the app process and **system_server**, carried over **Binder**.

The key property of Binder is that **the server learns the caller's uid and pid** — exactly what
system_server uses to check permissions. Every manager API has a backing system service
(e.g. `PackageManager` ↔ `PackageManagerService`); an app only needs that service's binder to talk
to it, and the system hands those binders out when the app process starts.

### What Shizuku does: proxy calls with an elevated identity

1. Start a persistent **Shizuku server** process with root or ADB (it runs as root / shell, so it
   naturally has higher privileges);
2. When an app starts, the server pushes its own **binder** to the app
   (client side: [`rikka.shizuku.ShizukuProvider`](api/provider/src/main/java/rikka/shizuku/ShizukuProvider.java));
3. The app **proxies** system-service calls through the Shizuku server: the server forwards them to
   system_server as shell/root and returns the results;
4. Binder reports the caller as shell/root, so higher-privilege checks pass.

The core of the proxy is [`Service#transactRemote`](api/server-shared/src/main/java/rikka/shizuku/server/Service.java)
(server-side forwarding) and [`ShizukuBinderWrapper`](api/api/src/main/java/rikka/shizuku/ShizukuBinderWrapper.java)
(the client turns ordinary binder calls into `transactRemote` transparently).

### Access control

Who may use this capability is controlled centrally by the manager and the server: a client app
declares `moe.shizuku.manager.permission.API_V23`, the manager grants it, and the server records
(`shizuku.json`) and enforces it. Once authorized, the app uses privileged interfaces as if they were
ordinary system APIs; the `UserService` mechanism additionally lets an app run its own code under
the server's identity.

ReShizuku keeps the same protocol, so **third-party client apps need no changes**.

## Usage

1. Install the APK and pick a start method:
   - **Root** — start directly on a rooted device;
   - **Wireless debugging** — Android 11+ can pair and start locally, no computer needed;
   - **ADB** — run the **one-click copied command** from the "Start with ADB" card on the home screen
     (it looks like `adb shell /data/app/…/lib/arm64/libshizuku.so`; the exact path varies per
     install, use whatever was copied).
2. Once the service runs, the home screen manages **authorized apps**, and the terminal provides `rish`.
3. Documentation site: <https://shizuku.remixqq.moe> (under construction; in-app help links already
   point here)

## Compatibility notes

- The permission name `moe.shizuku.manager.permission.API_V23` and the binder protocol constants are
  identical to upstream, so **all client apps using the Shizuku API work unchanged**;
- Server configuration lives in `/data/user_de/0/com.android.shell/shizuku.json`, independent of the
  manager's package name — grants survive a package rename;
- Client development docs: [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API)
  (vendored in this repo under `api/`).

## Building from source

Requirements:

- JDK 21
- Android SDK Platform **37.0** (`platforms;android-37.0`), build-tools 36, NDK 29, CMake 3.31
- Gradle 8.14 / AGP 8.10.1 (wrapper included)

```bash
git clone https://github.com/HentaiX2007/ReShizuku.git
cd ReShizuku
./gradlew :manager:assembleRelease   # output: out/apk/reshizuku-v<version>-release.apk
```

Notes:

- `api/` is vendored in this repository — **no** `git submodule update` needed;
- On Windows, AGP/AIDL fail when the project path contains non-ASCII characters.
  `android.overridePathCheck=true` is already set, but building from a plain ASCII path is still
  recommended (for example a directory junction: `mklink /J C:\build\reshizuku <path>`);
- Release signing: create `signing.properties` (`KEYSTORE_FILE` etc.) in the repo root, otherwise
  the debug key is used.

## License & attribution

Code is under **Apache 2.0** (see [LICENSE](LICENSE)); copyright belongs to upstream Shizuku and
its contributors.

Additional terms from upstream's license:

* You are forbidden to use the `manager/src/main/res/mipmap*/ic_launcher*.png` image files, except
  for displaying Shizuku itself;
* You are forbidden to use `Shizuku` as an app name, `moe.shizuku.privileged.api` as an application
  id, or to declare `moe.shizuku.manager.permission.*` permissions.

(The latter targets impersonation by third-party apps; this fork, as the manager, must declare
`API_V23` to stay client-compatible — its name, icon and package id are all changed to
ReShizuku / `moe.remixqq.shizuku`.)

Special thanks:

- [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) — upstream project and Rikka
- [RikkaApps/Shizuku-API](https://github.com/RikkaApps/Shizuku-API) — client API and `rish`
- Authors of every adopted pull request: [#2717](https://github.com/RikkaApps/Shizuku/pull/2717),
  [#2797](https://github.com/RikkaApps/Shizuku/pull/2797), [#2562](https://github.com/RikkaApps/Shizuku/pull/2562),
  [#2880](https://github.com/RikkaApps/Shizuku/pull/2880), [#2882](https://github.com/RikkaApps/Shizuku/pull/2882),
  [#2883](https://github.com/RikkaApps/Shizuku/pull/2883), [#2673](https://github.com/RikkaApps/Shizuku/pull/2673),
  [#2872](https://github.com/RikkaApps/Shizuku/pull/2872), [#1945](https://github.com/RikkaApps/Shizuku/pull/1945),
  [#2853](https://github.com/RikkaApps/Shizuku/pull/2853), [#2689](https://github.com/RikkaApps/Shizuku/pull/2689),
  [#2726](https://github.com/RikkaApps/Shizuku/pull/2726), [#2630](https://github.com/RikkaApps/Shizuku/pull/2630)

## Feedback

- Issues: <https://github.com/HentaiX2007/ReShizuku/issues>
