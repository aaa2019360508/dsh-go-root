## DSH Go · Root 模式 1.6.1-root.2

### 这一版修的是审计问题

代码审计（18 项）已全部处理，行为不变，只让工具链和错误出口更诚实：

- **Node 版本声明对齐**：桥的 `engines.node` 从 `>=20` 改成 `>=22.19`（实际用到 `module.registerHooks` 与 `zstdCompress`），PDF 版本门槛从 22.13 改成 22.15，和 `typeof` 兜底一致。
- **root 下不再假红**：`RLIMIT_FSIZE`、`chmod 000` 对 uid 0 不成立，相关 11 个用例改为显式 skip 并写明原因，普通用户下行为不变。
- **文档补前提**：`AGENTS.md`、`CONTRIBUTING.md`、`docs/architecture.md` 写清 Node ≥ 24、`DSH_PREFIX`、Linux 需要 `fonts-noto-cjk`；新增 `runtime/tests/prepare-prefix.sh`，一条命令备好 CI 同款前缀。
- **四个并行下超时的 Dart 用例**放宽到 60 s，并在注释里写明为什么依赖真实时间。
- **19 处空 `catch` 按语义分开**：纯清理的标注 best effort；读取失败的记 warning；持久化失败的走 `FlutterError.reportError`，诊断面板里能看到。
- **构建防错**：`tooling/build-apk.sh` 校验 `--build-name` 与 `app/pubspec.yaml` 一致，避免 APK 名和「关于」页对不上。
- 另修 `dsh_web.dart` 的多余下划线，聊天流动画的 TODO 换成保留原因。

跟上游 **v1.6.1** 同步（相对 v1.5.0 共 397 个提交），并补上最后一块：**完全权限档可以让整个引擎以 root 运行** —— 也就是 Operit 那种「AI 拿到一个真的 root 终端」。

### 同步上游 1.6.1

- **1.6.0 的大件**：小鲸鱼启动动画、声音与触感重做、视频壁纸与带声音的启动视频、从本地 `.tgz` 装插件、右侧栏信息页重做、工作区 PR 追踪、小屋里看聊天记录。
- **1.6.1**：启动动画播完自动进入 App。
- **v1.6.1 之后**：另并入上游 `main` 上还没发版的 331 个提交（手机 OCR 目标与已发布观察对齐、skill 读取绑定工具结果、CI 收尾），Root 补丁全部保留。
- Root 模式补丁全部保留：`RootPlugin` 与上游 `RemoteBackgroundService` 通道共存，Android Shell 的 Root 后端、root 授予无障碍、检查更新指向本仓库都还在。

### 新：引擎 root（完全权限档）

以前 Root 模式只把**单条命令**交给 `su`：引擎本身是 App uid，所以在引擎里跑 `pm`、`am`、`settings`、`uiautomator` 还得 `sudo` 包一层，逐条过闸门。现在多一个开关：

| | 单条命令（默认） | 引擎 root |
|---|---|---|
| 引擎进程 uid | App uid | **0** |
| `pm` / `am` / `settings` / `uiautomator` / `setprop` | 要 `sudo`，逐条过闸门 | **直接就能用** |
| 确认弹窗 | 按确认方式 | 没有（命令不经过 App） |
| 支付保护 | 逐条拦命令与路径 | **结构**：容器里没有 `/data` |

实现上把启动器拼好的整条 `proot` 命令交给 `su`，四个细节：

- **umask 000**：root 写出的文件 App uid 仍可读写；否则关掉这一档之后 rootfs 就废了。
- **`exec` + pid 文件**：记录的 pid 就是 PRoot 本身，停止时才有东西可杀。
- **停止整个走 `su`**：App uid 杀不掉 uid 0 的进程。先 TERM `dsh web`，等它退出，再 QUIT PRoot，最后 KILL 兜底。上次异常退出的残留 pid，会先在 `su` 里核对 `/proc/<pid>/cmdline` 还指着这个 rootfs 才动手（pid 会复用，杀错人不可接受）。
- **失败回落**：没 `su`、没授权，引擎照常在 App uid 起，「上次启动」写明原因。

打开：设置 → 能力 → Root 模式 → 访问范围选**完全权限** → 「让整个引擎以 root 运行」→ 重启引擎。

> 代价写清楚：命令不再经过 App，逐条闸门（含支付保护）在这一档里不再是防线。挡住支付数据的是结构——PRoot 的根文件系统里没有 `/data`。但 `pm clear`、`am start`、`settings put` 不再被拦。

### Root 仍是手机操控链路里的后端

- **Android Shell 的连接方式**多一个 **Root**（uid 0），逐条走 `RootControl.runCommand`：访问范围 / 确认 / 支付保护 / 记录照旧。
- **`WRITE_SECURE_SETTINGS`** 可以直接 `pm grant`，之后 `A11yKeeper` 自己把无障碍写回开启。
- 纯 root 设备（不装 Shizuku）也能：**Root 模式 → 一键授权 → 无障碍自动恢复 → 手机操控可用**。
- 主屏的读屏与点击仍走无障碍；root 后端是待办，原因与代价见 [`docs/root-mode-phone-control.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/root-mode-phone-control.md)。

### 检查更新

只读本仓库 `aaa2019360508/dsh-go-root` 的 Release（加 GitHub 加速镜像），上游下载桶 `dl.dshtui.com` 不参与——它会把 Root 版换成官方版。每次发版同时产出 `update.json`、`SHA256SUMS` 和 APK，版本号形如 `1.6.1-root.2`。

### 安装

1. 手机已 root（KernelSU / Magisk / APatch），并在管理器里给 DSH Go 授权。
2. 下载本页 `dsh-go-1.6.1-root.2-arm64.apk`（Android 8+，arm64）。debug 签名：装过官方版要先卸载官方版，数据不会自动迁移。
3. 首次启动按原版流程装好本机运行环境（约 1 GB）。
4. 设置 → 能力 → Root 模式 → 读提示 → 开启 → 「检测 root」→ 管理器弹窗选「允许（永久）」。
5. App 终端里 `sudo id` 看到 `uid=0(root)` 即成功。
6. 想要整机权限：访问范围选完全权限 → 打开「让整个引擎以 root 运行」→ 重启引擎，「上次启动」显示 `uid 0`。

### 风险

这是真的 root。模型判断失误或被恶意指令误导，可能删掉 `/data`、改系统设置、装模块导致无法开机。请先备份，只在自用设备上开。完全权限下没有确认弹窗；开了引擎 root 之后连命令闸门也不在路径上。

### 源码

本页只发布三个文件：**APK**、`SHA256SUMS`、`update.json`。

| 文件 | 内容 |
|---|---|
| [`ROOT-MODE.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/ROOT-MODE.md) | 设计与取舍（含「引擎 root」一节） |
| [`docs/root-mode-phone-control.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/root-mode-phone-control.md) | 主屏为什么还走无障碍 |
| [`docs/guide/zh/19-root-mode.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/guide/zh/19-root-mode.md) · [`en`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/guide/en/19-root-mode.md) | 使用指南（中 / 英） |

`main` 就是「上游 `v1.6.1` + Root 模式」的完整状态：

```bash
git clone https://github.com/aaa2019360508/dsh-go-root.git && cd dsh-go-root
git fetch --depth 1 https://github.com/ccch1mneyyy/dsh-Go.git v1.6.1
git diff --stat FETCH_HEAD HEAD
```

### 与上游

本仓库：[aaa2019360508/dsh-go-root](https://github.com/aaa2019360508/dsh-go-root)，基于 [ccch1mneyyy/dsh-Go](https://github.com/ccch1mneyyy/dsh-Go) **v1.6.1** 的社区补丁，代码 AGPL-3.0；`sdk/`、`examples/` 为 MIT。名称、标识与 Deepy / 鲸娘形象不在开源授权范围内。本项目不是官方版本，也不代表 DeepSeek。
