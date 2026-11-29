## DSH Go · Root 模式 1.4.1

跟上游 **v1.4.1** 同步（45 个提交），并把 Root 从「只给引擎一个 su」推进到**手机操控链路里的一等后端**：开了 Root 模式，Android Shell 不再需要 Shizuku，无障碍也不用你手动去系统设置点。

### 同步上游 1.4.1

- 解码速度并入 token 统计、子代理按谱系计数、插件市场首次使用风险声明、文本选区跨屏拖选、DSH Bot over tunnel、OHOS 真机图像打包与生命周期修复、更新检查在恢复前台时重查等。
- Root 模式补丁已重做到 `v1.4.1`，`DshFlutterEngine` 里 `RootPlugin` 与上游新增的 `RemoteBackgroundService` 通道共存。

### 检查更新：指向本仓库

之前这一版检查更新读的仍是上游 `ccch1mneyyy/dsh-go` 的 Release，而且上游的下载桶 `dl.dshtui.com/update.json` 排在第一位——那会把 Root 版换成官方版（签名不同，装了也起不来）。现在：

- 更新来源只有本仓库 `aaa2019360508/dsh-go-root` 的 Release，加上 GitHub 加速镜像；上游下载桶不再参与。
- 每次发版会同时产出 `update.json`、`SHA256SUMS` 和 APK，版本号形如 `1.4.1-root.1`（同一上游版本可以有 `-root.2`、`-root.3`，排序正确）。
- 社区页、点星提示仍指向上游，署名不变。

> 装过 1.4.0 及更早版本的手机，因为旧包的检查更新指向上游，需要手动装这一次；之后的版本能在应用内直接更新。

### Root 现在是 Android Shell 的后端

之前 `android_shell` 只认 Shizuku（uid 0/2000）和自连 ADB（uid 2000），root 直接被 uid 校验拒掉——这就是「root 比 Shizuku 还小」的直接原因。现在多一个 **Root** 后端：

| 后端 | 身份 | 需要什么 |
|---|---|---|
| Shizuku | uid 0 或 2000 | 装 Shizuku/Sui 并授权 |
| 自连 ADB | uid 2000 | 无线调试配对 |
| **Root** | **uid 0** | **Root 模式已开启并测试过 su** |

Root 后端**不是**另开一条 `su` 会话，而是逐条走 `RootControl.runCommand`：访问范围（只读/读写/完全权限）、确认方式、**支付保护**、命令记录全部照旧生效。也就是说这条通道永远做不了比引擎里的 `su` shim 更多的事，不会绕过你设的闸门。

设置路径：手机操控 › Android Shell › 连接方式 › Root。

### Root 可以直接授予「自动恢复无障碍」

`WRITE_SECURE_SETTINGS` 以前只能靠 Shizuku 或 ADB 授予，现在 Root 模式开着就能直接 `pm grant`（同样受访问范围限制：只读档会拒）。授予之后，`A11yKeeper` 会自己把「DSH 手机操控」的无障碍服务写回开启状态——不用再手动进系统设置。

于是「开了 root 还得手动开无障碍」这条断点被接上了：**Root 模式 → 一键授权 → 无障碍自动恢复**。

### 已知限制

- **主屏仍然走无障碍**：`screen` / `tap` / `type` / `scroll` 这些读屏和点击工具仍依赖无障碍服务，root 目前只接管了「系统命令」和「授予权限」两段。为什么这样、以及把主屏也交给 root 的方案与风险，写在 [`docs/root-mode-phone-control.md`](root-mode-phone-control.md)。
- **不打扰模式（后台屏）的 root 通道**仍是上游那套（`su` + `app_process` + 虚拟屏），和本页的 Root 模式是两个开关，互不影响。
- **debug 签名**：装过官方版要先卸载，数据不自动迁移。

### 怎么实现

不把整个引擎跑在 root 下，只提权单条命令：引擎仍是 App uid，`sudo` 走抽象 unix socket 到 App，App 用 `su -c` 执行（Magisk / KernelSU / APatch 同一种写法），超时就杀进程。每次启动随机生成 socket 名与 token，写在 `/var/lib/dsh-app/root/bridge.json`（0600）；引擎停止即关闭通道；安全模式不写 shim、不开通道。

### 源码

本页只发布三个文件：**APK**、`SHA256SUMS`（它的 SHA-256）、`update.json`（应用内更新读的清单）。
设计与文档都在仓库里，跟着代码一起更新：

| 文件 | 内容 |
|---|---|
| [`ROOT-MODE.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/ROOT-MODE.md) | 设计与取舍 |
| [`docs/root-mode-phone-control.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/root-mode-phone-control.md) | 主屏为什么还走无障碍、要补什么 |
| [`docs/guide/zh/19-root-mode.md`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/guide/zh/19-root-mode.md) · [`en`](https://github.com/aaa2019360508/dsh-go-root/blob/main/docs/guide/en/19-root-mode.md) | 使用指南（中 / 英） |

`main` 就是「上游 `v1.4.1` + Root 模式」的完整状态，想知道改了什么直接比对：

```bash
git clone https://github.com/aaa2019360508/dsh-go-root.git && cd dsh-go-root
git fetch --depth 1 https://github.com/ccch1mneyyy/dsh-Go.git v1.4.1
git diff --stat FETCH_HEAD HEAD
```

### 安装

1. 手机已 root（KernelSU / Magisk / APatch），并在管理器里给 DSH Go 授权。
2. 下载本页 `dsh-go-1.4.1-root.1-arm64.apk`（Android 8+，arm64）。本包用 debug 签名：装过官方版的手机要先卸载官方版，数据不会自动迁移。
3. 首次启动按原版流程装好本机运行环境（约 1 GB）。
4. 设置 → 能力 → Root 模式 → 读提示 → 开启 → 「检测 root」→ 管理器弹窗选「允许（永久）」。
5. 在 App 终端里 `sudo id`，看到 `uid=0(root)` 即成功。
6. 想让 Agent 直接跑 Android 系统命令：手机操控 → Android Shell → 连接方式选 **Root** → 连接。

### 风险

这是真的 root。模型判断失误或被恶意指令误导，可能删掉 `/data`、改系统设置、装模块导致无法开机。请先备份，只在自用设备上开。完全权限下没有确认弹窗，风险全部前移到按下「开启」的那一刻；支付保护挡得住正常的读写路径，挡不住一个自己编译程序去 `openat` 的 Agent。

### 与上游

本仓库：[aaa2019360508/dsh-go-root](https://github.com/aaa2019360508/dsh-go-root)，基于 [ccch1mneyyy/dsh-Go](https://github.com/ccch1mneyyy/dsh-Go) **v1.4.1** 的社区补丁，代码 AGPL-3.0；`sdk/`、`examples/` 为 MIT。名称、标识与 Deepy / 鲸娘形象不在开源授权范围内。本项目不是官方版本，也不代表 DeepSeek。
