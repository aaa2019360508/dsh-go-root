# Root 模式

> HarmonyOS 版没有这一页：Root 模式只在 Android 上提供，靠手机上的 su 管理器（KernelSU / Magisk / APatch）授权，鸿蒙设备上没有对应通道。

在 Android 上开启后，模型执行的命令会通过 `su` 拿到真实 root，能读写 `/data`、`/system` 和其他应用的数据。具体步骤见 Android 版的「Root 模式」页。

这是真的 root：删错目录、改错系统设置都可能让手机起不来。只在自用设备上开。
