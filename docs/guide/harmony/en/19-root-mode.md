# Root mode

> The HarmonyOS build has no such page: root mode exists on Android only, where the phone's su manager (KernelSU, Magisk or APatch) grants it. HarmonyOS devices have no equivalent channel.

On Android, turning it on runs the model's commands through `su` as real root, able to read and write `/data`, `/system` and other apps' data. The steps are in the Android guide's "Root mode" page.

This is real root: a wrong delete or a bad system setting can leave the phone unbootable. Use it on your own device only.
