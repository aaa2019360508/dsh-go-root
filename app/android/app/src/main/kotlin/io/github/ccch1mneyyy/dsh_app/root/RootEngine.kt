package io.github.ccch1mneyyy.dsh_app.root

import android.content.Context
import java.io.File

/**
 * 完全权限档的「引擎本身以 root 运行」。
 *
 * 只读与读写两档只把**单条命令**交给 `su`：引擎仍是 App uid，每条命令过一道闸门。完全权限
 * 这一档换成另一种做法 —— 整个 PRoot 由 `su -c` 拉起，引擎进程的宿主 uid 就是 0，于是引擎里
 * 任何一条命令（`pm`、`am`、`settings`、`uiautomator`、`setprop`、改文件属主）都不再需要走桥，
 * 也不需要确认。这是 Operit 那种「给 AI 一个 root 终端」的做法。
 *
 * 三件事让这件事可控：
 *
 *  1. **只有完全权限能用**：开关本身只在 `scope == full` 时可打开（见 [RootPolicy.engineRoot]）。
 *  2. **umask 000**：root 新建的文件是 666/777，关掉这一档之后 App uid 仍然读得动、改得动、
 *     删得掉，不会出现「整个 rootfs 变 root 所有、引擎起不来」。属主仍是 root，所以
 *     [RootControl.restoreOwnership] 只是把树收拾整齐，不是恢复可用性的前提。
 *  3. **停得掉**：App 杀不掉 uid 0 的进程，所以启动时把 shell 的 pid（`exec` 之后就是 PRoot
 *     的 pid）写进 `engine.pid`，停止时用一条 `su -c` 先 TERM 引擎、再 QUIT PRoot、最后 KILL
 *     兜底。`--kill-on-exit` 仍然负责回收 tracee。
 *
 * 支付保护在这一档里靠**结构**而不是靠拦截：引擎的根文件系统里没有 `/data`，支付 App 的数据
 * 在正常路径上不可达。命令闸门只保护经过 App 的那条通道，所以这一档里它不再是主要防线 ——
 * 页面上写明了这件事。
 */
object RootEngine {

    /** 这一档没生效的原因，写进日志和 Root 模式页。 */
    const val DISABLED = "disabled"
    const val SCOPE = "scope"
    const val SAFE_MODE = "safeMode"
    const val SU_MISSING = "suMissing"
    const val NOT_GRANTED = "notGranted"

    private const val DIR = "root-engine"
    private const val PID = "engine.pid"

    private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

    fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    fun pidFile(context: Context): File = File(dir(context), PID)

    fun readPid(file: File?): Int? = runCatching {
        file?.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()?.takeIf { it > 1 }
    }.getOrNull()

    /** POSIX single-quote; the value may contain anything but NUL and newlines. */
    fun quote(value: String): String {
        require('\u0000' !in value && '\n' !in value && '\r' !in value) { "root engine: invalid shell argument" }
        return "'" + value.replace("'", "'\\''") + "'"
    }

    /**
     * The one command `su -c` runs: `umask`, the environment the launcher composed, the pid the
     * stop path needs, then `exec` so that pid is the PRoot process itself.
     *
     * Values that cannot be quoted (a newline in an API key, say) are dropped with [onDrop] rather
     * than failing the launch: a missing variable is a smaller problem than an engine that does
     * not start, and the caller logs it.
     */
    fun script(
        argv: List<String>,
        env: Map<String, String>,
        cwd: File,
        pidFile: File,
        onDrop: (String) -> Unit = {},
    ): String = buildString {
        // Root-created files stay readable and writable for the App uid: turning this scope off
        // must not leave a rootfs the engine can no longer write.
        append("umask 000\n")
        append("cd ").append(quote(cwd.absolutePath)).append(" || exit 97\n")
        for ((key, value) in env) {
            if (!ENV_NAME.matches(key)) continue
            val quoted = try {
                quote(value)
            } catch (_: IllegalArgumentException) {
                onDrop(key)
                continue
            }
            append("export ").append(key).append('=').append(quoted).append('\n')
        }
        append("echo \$\$ > ").append(quote(pidFile.absolutePath)).append('\n')
        append("exec ").append(argv.joinToString(" ", transform = ::quote)).append('\n')
    }

    /** `su -c <script>`: the whole engine launch, evaluated by the phone's own shell as uid 0. */
    fun command(suPath: String, script: String): List<String> = listOf(suPath, "-c", script)

    /**
     * Stops a root engine from the outside. `proot` ignores SIGTERM, so DSH goes first (the pid file
     * its launch command writes), then PRoot gets SIGQUIT, which takes every remaining tracee with
     * it; SIGKILL is the floor. Always exits 0: a missing process is the goal, not an error.
     */
    fun stopScript(enginePid: Int?, nodePid: Int?, rootfs: File? = null): String = buildString {
        if (nodePid != null) {
            // The guest pid file outlives a crash, and a pid can be reused: TERM only a process
            // whose command line still names this rootfs. QUIT to PRoot below is unconditional,
            // so a missed guard costs the graceful exit, not the stop.
            if (rootfs != null) {
                append("if grep -qaF ").append(quote(rootfs.absolutePath)).append(" /proc/").append(nodePid)
                append("/cmdline 2>/dev/null; then kill -TERM ").append(nodePid).append(" 2>/dev/null; fi\n")
            } else {
                append("kill -TERM ").append(nodePid).append(" 2>/dev/null\n")
            }
        }
        if (enginePid != null) {
            // Wait for DSH's graceful exit before SIGQUIT: a QUIT to PRoot kills tracees outright.
            append("i=0\n")
            append("while [ \$i -lt 40 ] && [ -d /proc/").append(enginePid).append(" ]; do ")
            append("sleep 0.1 2>/dev/null || sleep 1; i=\$((i+1)); done\n")
            append("kill -QUIT ").append(enginePid).append(" 2>/dev/null\n")
            append("sleep 1\n")
        }
        val targets = listOfNotNull(enginePid, nodePid).distinct()
        if (targets.isNotEmpty()) append("kill -KILL ").append(targets.joinToString(" ")).append(" 2>/dev/null\n")
        append("exit 0\n")
    }

    /**
     * Kills a leftover engine from an earlier launch, but only when [pid] still names [rootfs]:
     * pids are reused across reboots, and a uid-0 kill of a stranger would be unforgivable.
     *
     * The check runs **inside** `su` on purpose. The App uid cannot read `/proc/<pid>/cmdline` of a
     * uid-0 process at all (SELinux), so doing it here in Kotlin would always answer "not ours"
     * and leave the old engine holding the port.
     */
    fun killIfEngineScript(pid: Int, rootfs: File): String = buildString {
        append("if grep -qaF ").append(quote(rootfs.absolutePath)).append(" /proc/").append(pid)
        append("/cmdline 2>/dev/null; then kill -KILL ").append(pid).append(" 2>/dev/null; echo killed; fi\n")
        append("exit 0\n")
    }

    /** Whether [pid] is still there; also answered by `su`, for the same reason. */
    fun aliveScript(pid: Int): String = "[ -d /proc/$pid ] && echo alive\nexit 0\n"
}
