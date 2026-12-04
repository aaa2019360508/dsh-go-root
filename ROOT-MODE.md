# DSH Go · Root 模式

> 让 DSH 里的 AI Agent 直接以手机的真实 root 身份读写整个 Android 文件系统——包括 `/data`、
> `/data/data`、`/data/adb`、`/system`。基于 [ccch1mneyyy/dsh-Go](https://github.com/ccch1mneyyy/dsh-Go)
> 的社区补丁，支持 **KernelSU / Magisk / APatch**。三档访问范围（只读 / 读写 / 完全权限），
> 加一条**不可关闭的支付保护**。

![状态](https://img.shields.io/badge/Android-8%2B-4B67B4) ![许可](https://img.shields.io/badge/许可-AGPL--3.0-4B67B4)

---

## 这是什么

原版 DSH Go 把 Ubuntu 跑在 PRoot 里，引擎看到的是一个**假 root**：`id` 显示 `uid=0`，但真实进程还是
App 的 uid，所以 `/data/data` 一律 `EACCES`。手机存储只能通过「访问手机文件」拿到 `/sdcard`，
其他应用的私有数据、`/data/adb`、系统分区都碰不到。

Root 模式补上了这一段：App 通过手机上的 `su`（KernelSU / Magisk / APatch 提供）拿真实 root，
再把一个**受策略约束的 root 通道**装进访客环境。于是引擎里任何一条命令都可以：

```bash
sudo ls /data/data                       # 其他应用的私有目录
sudo cat /data/data/com.tencent.mm/...   # root 专属文件
dsh-root list /data/adb/modules          # 结构化列目录
echo hello | dsh-root write /data/local/tmp/x   # 二进制安全写入
```

Agent 也会被告知这件事：开启后 `AGENTS.md` 里多一节「Root 模式」，说明能做什么、哪些地方不要碰。

## 为什么默认不是「整个引擎跑在 root 下」

最省事的做法是 `su -c proot ...` 把整个 PRoot 提权，但那样 rootfs 里所有文件都会被写成 root 所有，
之后关掉 root 模式再启动就全线 `EACCES`，而且引擎、插件、网页版全部拿到了 root，出事没有边界。
所以**默认**只提权**单条命令**：引擎仍是 App uid，只有你（或模型）明确调用的那条命令走 `su`。
PRoot 的 `-b /data` 也一样不行——proot 是用户态翻译，宿主上的 `open()` 仍然是 App uid，绑进去也读不了。

1.6.1 起，整包提权作为**完全权限档里的一个单独开关**提供（见「引擎 root」一节），默认关，
两条路各自成立。

## 怎么工作

```text
引擎（PRoot, App uid）
  └─ sudo / su / dsh-root           ← 写进 rootfs 的 shim（/usr/local/bin）
        └─ node /opt/dsh-go/root/dsh-root.mjs
              └─ 抽象 unix socket  @dsh-app.root.<random>
                    └─ App 进程 RootBridge（校验 uid + 本次启动的 token）
                          ├─ RootPolicy：只读/读写、确认级别、破坏性命令识别
                          └─ RootShell：su -c "<命令>"（Magisk/KernelSU/APatch 同一种写法）
                                └─ 手机的真实 root
```

- **一条命令一个进程**：`su -c` 有超时，超时就 `destroyForcibly`，不会留下会话、不会串输出。
- **每次启动重新发牌**：socket 名与 token 每次启动随机生成，写在 `/var/lib/dsh-app/root/bridge.json`（0600）；
  引擎停止时通道关闭，shim 保留但连不上。
- **访客可见 ≠ 人可以不管**：同 uid 的代码本来就能连上（和手机操控的威胁模型一致），真正的门是
  策略与确认弹窗，不是 token。
- **不出现在安全模式**：安全模式不写 shim、不开通道。

## 五个开关

| 设置 | 取值 | 作用 |
| --- | --- | --- |
| 开启 Root 模式 | 开 / 关 | 关：不写 shim、通道关闭；开：先 `su -c id` 探测并缓存结果 |
| 访问范围 | 只读 / 读写 / 完全权限 | 只读：非只读命令在**调用 su 之前**就被拒绝（`read_only_scope`）；读写：按确认级别弹窗；完全权限：不再询问。`dsh-root write` 走同一道门，不经过命令行判定也一样被拒 |
| 确认方式 | 不确认 / 危险操作确认（默认）/ 每次确认 | 需要确认时 App 弹窗，60 秒无响应按拒绝处理。完全权限下不生效 |
| 支付保护 | 恒开 | 支付类应用的包名与数据目录一律拒绝，三档范围都一样，没有开关 |
| 引擎 root | 开 / 关（默认关） | 只在完全权限档可开；开：下次启动整条 `proot` 命令交给 `su`，引擎 uid 0，见「引擎 root」一节 |

「危险操作」是一张正则表：`rm -rf /`、`rm -rf /data`、`mkfs`、`dd of=/dev/block`、`mount -o remount`、
`pm uninstall`、`settings put`、`reboot`、`flash`、`insmod`、`curl | sh` 等。它只是提示，不是沙箱。

## 完全权限：把方向盘交出去

完全权限（`scope=full`）是给「让它自己跑完」的场景准备的：模型执行任何 root 命令都不再弹窗，
`rm -rf`、`settings put`、装模块都直接生效。确认判定被整条短路，`approval` 那一项在这一档下不起作用，
命令仍然逐条进记录。

为什么还要留着前两档：**不确认和只读解决的是两个不同的问题**。只读是「让它查，但别改」，
完全权限是「改也行，别烦我」。多数人多数时候要的是前者；后者适合一次性任务、测试机、或者你已经
把要它做的事写死在提示词里。

打开它要过一道单独的确认弹窗（不是列表里点一下就算），因为它撤销的是后面所有命令的最后一道人工闸门。

## 引擎 root：让整个引擎拿到 uid 0（1.6.1 起）

Operit 那种「AI 拿到一个 root 终端」的体验，靠的是整个引擎就是 root。这一档现在也能开，但它是
**完全权限档里的第二个开关**，不是范围调大就自动生效——想的是「别弹窗」和想的是「整个引擎拿 root」
是两件事，得分别同意。

| | 单条命令（默认） | 引擎 root |
|---|---|---|
| 引擎进程 uid | App uid | **0** |
| 引擎里的 `pm` / `am` / `settings` / `uiautomator` / `setprop` | 要 `sudo` 包一层，逐条过闸门 | **直接就能用** |
| 确认弹窗 | 按确认方式 | 没有（命令不经过 App） |
| 支付保护 | 逐条拦命令与路径 | **结构**：容器里没有 `/data` |
| 安全模式 | 不写 shim | 永不启用 |

实现上是把启动器拼好的那条 `proot` 命令**整条**交给 `su`：

```bash
umask 000                                     # root 写出的文件，App uid 仍可读写
cd '<rootfs 的父目录>' || exit 97
export PATH='...'                             # 启动器算好的环境，逐条单引号转义
export ...                                    # 含换行的值直接丢弃（不猜）
echo $$ > '<files>/root-engine/engine.pid'    # exec 之后这个 pid 就是 PRoot
exec '/…/proot' '--kill-on-exit' '-r' '…' …
```

四个细节决定它能不能用：

- **umask 000**：不加的话 root 写出的文件是 600，关掉这一档之后 App uid 读不动、删不掉，rootfs 就废了。
  加了之后属主仍是 root，但 666/777 让引擎照常工作；「恢复文件属主」只是把树收整齐，不是可用性前提。
- **`exec` 与 pid 文件**：`exec` 让记录的 pid 就是 PRoot 本身，停止时才有东西可杀。
- **停止整个走 `su`**：App uid 杀不掉 uid 0 的进程。停止脚本先 TERM `dsh web`，等它退出，再 QUIT PRoot
  （QUIT 会带走所有 tracee），最后 KILL 兜底。上次异常退出留下的 pid，会先在 `su` 里核对
  `/proc/<pid>/cmdline` 还指着这个 rootfs 才动手——pid 会被复用，杀错人是不可接受的。
- **失败就回落**：没找到 `su`、管理器没授权，引擎照常在 App uid 起，Root 模式页的「上次启动」会写明原因。

代价写清楚：命令不再经过 App，所以逐条闸门（含支付保护）在这一档里**不再是防线**。真正挡住支付数据的
是结构——PRoot 的根文件系统里没有 `/data`，`/data/data/<支付应用>` 在正常路径上不可达。但 `pm clear`、
`am start`、`settings put` 这类操作不再被拦，模型一条错命令就是真的错。

打开路径：设置 → 能力 → Root 模式 → 访问范围选**完全权限** → 「让整个引擎以 root 运行」→ 下次启动生效。
「上次启动」那一行会告诉你这次到底是不是 uid 0。

## 支付保护：唯一不受范围影响的一条

`PaymentGuard` 是硬编码名单，没有开关、不从网络更新——一份可以关掉的名单等于没有名单。判定三件事：

1. **包名**：支付宝、微信、QQ（QQ 钱包）、云闪付、数字人民币、京东金融、度小满、PayPal、
   Google 钱包、Samsung Pay、小米钱包、华为钱包，以及工行/建行/中行/农行/交行/邮储/招行/中信/
   民生/兴业/平安/光大/广发/华夏/浦发等银行客户端（含 `com.icbc.` 这类前缀，覆盖信用卡与企业版）。
   命令或路径里出现这些包名就拒（`payment_guard:<包名>`），`pm` / `am` / `cmd` 一样。
2. **路径**：`/data/data/<包>`、`/data/user/0/<包>`、`/data/user_de/0/<包>`、`/data/app/<包>-*`、
   `/sdcard/Android/data/<包>` 落在名单里就拒。文件通道的 read / write / list / stat 共用这道门。
3. **整棵读取**：`cp -r /data/data`、`tar ... /data/data`、`grep -r ... /data/data`、
   `cat /data/data/*/...`、`find /data/data -exec cat` 这类「把整棵树搬走」的命令一律拒
   （`payment_guard_bulk`），因为通配符会把支付应用一起带走。只看元数据的 `ls`、`du`、`stat`、
   `find -maxdepth 1` 不受影响，否则日常排查都没法做。

微信整包在列，不按插件拆：微信支付、收款码、账单都在同一个 `/data/data/com.tencent.mm` 下，按目录
分不开。这条会连带挡住聊天数据，是刻意的取舍——少读一份聊天记录，比多读一份账单便宜。

**它不是沙箱**。它拦的是模型递过来的命令，不是内核里的访问控制：一个能自己写 C 程序、自己调
`openat` 的 Agent 仍然绕得过去（虽然它得先编译再执行，而且每条命令都会进记录）。要真正的硬隔离，
得给 root 进程单独一个 SELinux 域并写 neverallow，那是另一个量级的工程。这里的目标是「正常使用
路径上碰不到」，不是「理论上不可能」。

## 和手机操控的关系（1.4.1 起）

Root 不再只是「给引擎一个 `su`」，它也是手机操控链路里的一等后端：

| 位置 | 以前 | 现在 |
|---|---|---|
| Android Shell 的连接方式 | 只认 Shizuku / 自连 ADB，root 被 uid 校验拒掉 | 多一个 **Root**（`uid=0`），逐条走 `RootControl.runCommand`，访问范围 / 确认方式 / 支付保护 / 记录照旧 |
| 授予 `WRITE_SECURE_SETTINGS`（自动恢复无障碍） | 只能靠 Shizuku 或 ADB | Root 模式开着就能 `pm grant`，之后 `A11yKeeper` 自己把无障碍写回开启 |

所以纯 root 设备（不装 Shizuku）也能：**Root 模式 → 一键授权 → 无障碍自动恢复 → 手机操控可用**。

**主屏的读屏与点击仍然走无障碍**：`screen` / `tap` / `type` / `scroll` 没有 root 后端。为什么、
以及把它补上要付什么代价（`uiautomator dump` 的延迟、`input text` 不能输中文、安全闸门要重写），
写在 [`docs/root-mode-phone-control.md`](docs/root-mode-phone-control.md)。

## 装与用

1. 手机已 root（KernelSU / Magisk / APatch 任一），并在管理器里给 DSH Go 授权。
2. 安装本仓库 Release 里的 APK（arm64），首次启动按原版流程装好本机运行环境。
3. 设置 → 能力 → **Root 模式** → 读风险提示 → 开启 → 「检测 root」。
   管理器弹授权时选「允许（永久）」。
4. 回聊天里让 Agent 干活，例如：*「用 root 看看 /data/data 下哪些应用占空间最大」*。
5. 想让引擎本身（`pm`、`am`、`uiautomator`、`setprop`）直接以 root 跑：访问范围选**完全权限**，
   再打开「让整个引擎以 root 运行」，重启引擎；Root 模式页的「上次启动」显示 `uid 0` 即生效。

命令行自查（在 App 的终端里）：

```bash
dsh-root info                 # 策略与通道状态
sudo id                       # uid=0(root) 即成功
dsh-root list /data/data | head
```

## 边界与风险

- **这是真的 root**。模型判断失误、被网页或文件里的恶意指令误导，都可能删掉 `/data`、改系统设置、
  装模块导致无法开机。请先备份，只在自用设备上开。完全权限下没有确认弹窗，风险全部前移到你按下
  「开启」的那一刻。
- **支付保护是闸门，不是沙箱**：它挡住的是命令与路径，不是内核权限。别把它当成「可以放心让模型
  随便跑」的理由。开了「引擎 root」之后连这道闸门也不在路径上，只剩「容器里没有 `/data`」这一层结构。
- **不要碰**：`/data/adb`（root 管理器自身）、`/data/system`（锁屏与账户）、`/data/misc`（密钥）。
  文档里已写进 Agent 的提示，但提示不是强制。
- **SELinux**：部分 ROM 上 `su` 域受限，`/data/data` 仍可能被拒；报错就是被拒，不是 App 的 bug。
- **多用户/工作资料**：`/data/user/<id>` 需要对应权限，工作资料的数据不一定可达。
- **确认弹窗依赖 App 在前台**：后台任务遇到需要确认的命令会直接被拒绝（不会静默放行）。

## 和 Operit 的关系

思路参考 [Operit](https://github.com/AAswordman/Operit)：它把 root 终端直接交给 AI，并把权限做成
`ROOT > DEBUGGER(Shizuku) > ACCESSIBILITY > STANDARD` 的分级链，同一套工具在每一级都有实现。
这里保留了「一条命令一个 `su`」的模型，但加了四件 Operit 没有的东西——**访客侧 shim（Agent 无需学新工具，
`sudo` 就行）**、**三档访问范围**、**破坏性命令确认**、**不可关闭的支付保护**，并且完全复用 DSH Go 自己的
启动、日志与安全模式。1.4.1 起，「分级链」这一半也补了前两段：Android Shell 的 root 后端与 root 授予
安全设置（见上一节）；1.6.1 起补上第三段「引擎本身是 root」，也就是 Operit 的 `RootUITools` 那一层的
前提。主屏的读屏与点击仍走无障碍，root 后端是待办。

## 许可

代码沿用上游 **AGPL-3.0**（`sdk/`、`examples/` 为 MIT）。DSH Go 的名称、标识与 Deepy / 鲸娘形象不在
开源授权范围内，本仓库是社区补丁，不是官方版本，也不代表 DeepSeek。
