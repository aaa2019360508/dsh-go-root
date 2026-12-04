# Root 与手机操控：为什么 root 之前比 Shizuku 小，接下来怎么补

> 这份文档解释 1.4.1-root.1 里改了什么、没改什么，以及把「主屏也交给 root」这件事的具体做法与代价。
> 1.6.1 补了「引擎 root」一档，它改变了这件事的算法，见文末第六节。
> 参考实现：[AAswordman/Operit](https://github.com/AAswordman/Operit)。

## 一、之前的实际结构

DSH Go 的手机操控有两套互不相干的世界，Root 模式（本仓库的补丁）只挂在第三个角落里：

| 世界 | 入口 | 身份 | 能力 |
|---|---|---|---|
| 主屏 | 无障碍服务 `PhoneA11yService` | App uid + 无障碍 | 读 UI 树、截图、点按、输入、滚动 |
| 后台屏（不打扰模式） | `PrivilegedDisplayCore`（`su` / Shizuku / ADB 启的 `app_process`） | uid 0 或 2000 | 虚拟屏上的读屏、注入、截图 |
| Android Shell | `AndroidShellController` | Shizuku 0/2000、ADB 2000 | 一次性 `sh` 命令 |
| **Root 模式（补丁）** | `RootBridge` + `su` shim | 引擎内的命令走 uid 0 | 只影响 **PRoot 里的 Agent**，与上面三套无关 |

于是出现三种「root 反而更小」的观感，都是结构造成的，不是配置问题：

1. **`android_shell` 直接拒绝 root**：`ShellProtocol.validUid` 只认 `adb=2000`、`shizuku∈{0,2000}`，`PhoneAndroidShell.run` 的确认回调里 `root` 一律 `DENY`。root 明明是最高的身份，却连这条通道都进不去。
2. **主屏只认无障碍**：`screen` / `tap` / `type` / `scroll` 的实现全部在 `phone/a11y/` 里，没有无障碍服务就没有 UI 树，root 帮不上忙。
3. **授予 `WRITE_SECURE_SETTINGS` 只走 Shizuku/ADB**：`SecureSettingsGrant.path()` 里虽然有 `ROOT` 常量，但从来没有分支返回它——所以「自动恢复无障碍」这条链在纯 root 设备上断掉，用户还得手动去系统设置点开关。

## 二、Operit 的做法（对照）

Operit 把权限做成一条**分级链**，同一套工具在每一级都有实现，取当前可用的最高级：

```
AndroidPermissionLevel: ROOT > ADMIN > DEBUGGER(Shizuku/ADB) > ACCESSIBILITY > STANDARD
ShellExecutorFactory.getHighestAvailableExecutor()   // 从高到低找第一个可用的
```

UI 工具也是按级并行的三个实现：

| 实现 | 手段 |
|---|---|
| `AccessibilityUITools` | 无障碍服务 API（树、手势） |
| `DebuggerUITools` | Shizuku/ADB shell：`input tap`、`uiautomator dump` |
| `RootUITools` | `su -c`：`uiautomator dump --display-id N`、`screencap`、`input` |

关键点不是「root 更强」，而是**root 是同一组工具的另一个后端**，所以缺了无障碍也不会整条链失效，只是降级到命令行的语义。

## 三、这一版改了什么

只做了两段，都是小改动、可审计：

1. **`android_shell` 增加 Root 后端**（`uid=0`）
   - `ShellProtocol.validUid("root", 0) = true`；`PhoneAndroidShell.run` 放行 `root`/`0`。
   - `AndroidShellController` 新增 `root` 分支：不走常驻链路，逐条调用 `RootControl.runCommand`，
     因此**访问范围、确认方式、支付保护、命令记录全部照旧生效**，不会绕过 Root 模式的闸门。
   - 设置页多一个「Root」连接方式；连接时探一次 `su`（管理器可能弹授权框），任务路径上不再探。
2. **Root 可以直接授予 `WRITE_SECURE_SETTINGS`**
   - `SecureSettingsGrant.path(..., root = true)` 返回 `ROOT`，`PhoneControl.grantSecureSettings` 用
     `RootControl.runCommand("pm grant <pkg> android.permission.WRITE_SECURE_SETTINGS")` 执行。
   - 之后 `A11yKeeper` 的自动恢复照常工作：无障碍被系统关掉时自己写回。

结果：**开 Root 模式 → 一键授权 → 无障碍自动恢复 → 手机操控可用**，不再需要装 Shizuku。

## 四、还没做：主屏交给 root

`screen` / `tap` / `type` / `scroll` 仍然需要无障碍。要让 root 接管主屏，等价于实现一个
`RootUITools`（Operit 的第三条实现），并让它满足现有的工具契约：

| 现有契约 | root 后端怎么实现 | 代价 |
|---|---|---|
| UI 树（`UiTree`，带编号/坐标/可点性） | `uiautomator dump --display-id 0 /data/local/tmp/x.xml` 后解析 | 1–2 秒/次，比无障碍慢一个量级；`dump` 在部分页面（游戏、视频、部分 WebView）拿不到节点 |
| 截图（`ScreenShooter`，可带元素编号） | `screencap -p /data/local/tmp/x.png` | 需要可写路径与清理；DRM/安全窗口仍然黑屏 |
| 点按 / 长按 / 滑动（`Actuator`） | `input tap|swipe|motionevent` | 没有「元素语义」校验，坐标错了就是点错地方 |
| 输入文字（`TYPE`，含回读） | `input text`（ASCII）或广播到输入法 | **`input text` 不能输入中文/emoji**，这是硬伤；要中文得走剪贴板或自带输入法 |
| 安全闸门（`SafetyGate`、`ProtectedPages`、密码框、支付页） | 需要重新实现：从 `dump` 的属性推断密码框、从包名判断支付页 | 这是最容易被削弱的部分，不能为了「能点」把闸门丢掉 |

结论：主屏 root 后端不是「再加一个 if」，而是**把无障碍那套语义在命令行上重建一遍**，其中
「中文输入」和「安全闸门」两处必须单独设计。这也是我这一版没有直接动它的原因——没有真机验证
的情况下改 39k 行安全相关代码，风险远大于收益。

### 建议的落地顺序

1. **只读优先**：先做 `screen`（`uiautomator dump` + `screencap`）的 root 实现，`tap`/`type` 暂时仍要求无障碍。
   这样「看一眼」不再依赖无障碍，风险最低。
2. **按元素点按**：用 dump 出来的 `bounds` 做 `input tap`，并复用现有的「元素编号 → 坐标」校验；
   同时把 `ProtectedPages` / 密码框判定按 dump 属性重写，缺一不可。
3. **文字输入**：中文走「剪贴板 + 粘贴」或内置输入法，不用 `input text`。
4. **后端选择**：仿 Operit 的 `getHighestAvailableExecutor()`，在 `PhoneControl` 里按
   `root > 无障碍 > 无` 排序，页面显示当前实际后端与降级原因。

每一步都要在真机上过一遍 `PhoneSelfCheck`（`phone_self_check.dart` 已有目标页与判据），
并保留「无无障碍时明确告诉模型能力受限」的提示，而不是静默降级。

## 五、验证清单（本版）

在真机上按顺序确认：

1. Root 模式页「检测 root」→ `su` 授权 → `sudo id` 显示 `uid=0(root)`。
2. 手机操控 › Android Shell › 连接方式 › Root → 连接 → 状态「已连接」，uid 显示 0。
3. 让 Agent 执行 `android_shell`：`id` 应返回 `uid=0(root)`；`ls /data/data` 应成功。
4. 只读档下同一命令应回 `read_only_scope`；点名支付应用的命令应回 `payment_guard:<包名>`。
5. 关掉无障碍服务 → 手机操控页点「授权并开启」→ 按钮应显示「通过 Root 授予」→ 授予后无障碍自动恢复。
6. 卸载 Shizuku（或停掉 Sui）后重复 2–5，全部应仍然可用。

## 六、1.6.1：引擎 root 之后

1.6.1 起，完全权限档可以把**整个引擎**交给 `su`（引擎进程 uid 0，见 [`ROOT-MODE.md`](../ROOT-MODE.md) 的「引擎 root」一节）。
这让「主屏交给 root」这件事分成两半，代价完全不同：

**已经能用的那一半（引擎侧）**：引擎本身就是 root，Agent 在终端里可以直接跑

```bash
uiautomator dump /data/local/tmp/ui.xml && cat /data/local/tmp/ui.xml
screencap -p /data/local/tmp/s.png
input tap 540 1200
```

不需要 `sudo`、不需要无障碍、不需要 App 参与。也就是说「看一眼屏幕」「点一下」在**命令行语义**上今天就能做，
只是它不是 `phone_screen` / `phone_tap` 这些工具，模型得自己拼命令、自己解析 XML。

**还没做的那一半（工具侧）**：`phone_screen` / `phone_tap` / `phone_type` / `phone_scroll` 仍在 App 里，
仍走无障碍。把它们的后端换成 root，仍然是第四节那张表的四行代价：`uiautomator dump` 的延迟、`input text`
不能输中文、`SafetyGate` 要按 dump 属性重写。

所以顺序变了：先看「模型自己拼命令」这条路在真机上够不够用（够用就不必改 App 的安全闸门），
不够用再按第四节的顺序补工具后端。这条判断要真机，不是代码问题。
