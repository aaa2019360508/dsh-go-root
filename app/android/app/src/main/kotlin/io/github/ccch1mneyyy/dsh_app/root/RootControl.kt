package io.github.ccch1mneyyy.dsh_app.root

import android.content.Context
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Root mode, one owner for the whole app: the switch, the bridge the guest talks to, the shell
 * that runs `su`, and the queue of commands waiting for a tap.
 *
 * [RuntimeController] calls [prepareLaunch] before the engine starts and [onEngineStopped] when it
 * goes away, so the guest only ever sees shims while an engine is running under a listening
 * bridge. Nothing here runs `su` on its own: [refresh] is the only probe, and only the page or the
 * switch asks for it, because that call can show the manager's own authorization dialog.
 */
class RootControl private constructor(private val app: Context) {

    data class Confirm(val id: String, val command: String, val reason: String)

    interface Listener {
        /** Asked on a bridge worker; [approve] has to be called for the worker to continue. */
        fun onConfirm(confirm: Confirm)
        fun onStatus(status: Map<String, Any?>)
    }

    private val policy = RootPolicy.get(app)
    private val shell = RootShell { line -> log(line) }
    private val bridge = RootBridge(policy, shell, ::log, ::confirm)
    private val pending = ConcurrentHashMap<String, ArrayBlockingQueue<Boolean>>()

    @Volatile private var listener: Listener? = null
    @Volatile private var lastStatus: RootShell.Status? = null
    @Volatile private var rootfs: File? = null
    /** 上一次引擎启动是否真的以 root 跑；null 表示本次 App 生命周期里还没启动过。 */
    @Volatile private var lastEngineRoot: Boolean? = null
    @Volatile private var lastEngineRootFallback: String? = null
    private val lines = ArrayList<String>()

    fun attach(listener: Listener) { this.listener = listener }

    fun detach(listener: Listener) {
        if (this.listener === listener) this.listener = null
    }

    /** Called by the engine launcher with the rootfs it is about to use. */
    fun prepareLaunch(rootfs: File): Boolean {
        this.rootfs = rootfs
        if (!policy.enabled) {
            RootGuest.prepare(rootfs, null, false)
            bridge.stop()
            return false
        }
        val endpoint = try {
            if (bridge.listening) bridge.endpoint else bridge.start()
        } catch (e: Exception) {
            log("[dsh-app] root mode: bridge failed: ${e.message}")
            return false
        }
        val ok = RootGuest.prepare(rootfs, endpoint, true)
        if (!ok) log("[dsh-app] root mode: guest files not written; the engine runs without su")
        return ok
    }

    fun onEngineStopped() {
        bridge.stop()
    }

    /** 启动器在拉起引擎前后各调一次：真实生效与否，以及没生效的原因。 */
    fun recordEngineRoot(active: Boolean, fallback: String?) {
        lastEngineRoot = active
        lastEngineRootFallback = fallback
        if (active) policy.engineRootUsed = true
        publish()
    }

    /** 给启动器用的一条 `su -c id`：只在引擎 root 打开时调用，可能会弹管理器自己的授权框。 */
    fun canRoot(timeoutMs: Long = 12_000): Boolean = shell.canRoot(timeoutMs)

    fun suPath(): String? = shell.suPath()

    /**
     * Stops a root engine. [enginePid] is the pid [RootEngine] recorded before `exec` (PRoot
     * itself), [nodePid] the one the launch command writes (`dsh web`). Both may be null when the
     * launch never got that far.
     */
    fun stopRootEngine(enginePid: Int?, nodePid: Int?, rootfs: File? = null): Boolean {
        if (enginePid == null && nodePid == null) return true
        val result = shell.runCommand(RootEngine.stopScript(enginePid, nodePid, rootfs), timeoutMs = STOP_TIMEOUT_MS, maxBytes = 8192)
        val ok = result.exit == 0
        log("[dsh-app] root engine: stop ${listOfNotNull(enginePid, nodePid).joinToString("/")} → ${if (ok) "ok" else result.error ?: "exit ${result.exit}"}")
        return ok
    }

    /**
     * Kills a leftover engine, but only if [pid] still names [rootfs]. Returns whether it did.
     * The App uid cannot signal a uid-0 process, so this borrows `su` once.
     */
    fun killRootEngineIf(pid: Int, rootfs: File): Boolean {
        val result = shell.runCommand(RootEngine.killIfEngineScript(pid, rootfs), timeoutMs = STOP_TIMEOUT_MS, maxBytes = 4096)
        val killed = result.output.contains("killed")
        log("[dsh-app] root engine: leftover $pid ${if (killed) "killed" else "is gone or not ours"}")
        return killed
    }

    /** Whether a uid-0 engine process is still alive; answered by `su`, not by this uid. */
    fun rootEngineAlive(pid: Int): Boolean =
        shell.runCommand(RootEngine.aliveScript(pid), timeoutMs = 8_000, maxBytes = 4096)
            .output.contains("alive")

    // ---- page / switch ----

    fun status(): Map<String, Any?> = buildMap {
        put("enabled", policy.enabled)
        put("scope", policy.scope)
        put("writeAccess", policy.writeAccess)
        put("fullAccess", policy.fullAccess)
        put("approval", policy.approval)
        put("paymentGuard", PaymentGuard.size)
        put("acknowledged", policy.acknowledged)
        put("engineRoot", policy.engineRoot)
        put("engineRootAllowed", policy.engineRootAllowed)
        put("engineRootActive", policy.engineRootActive)
        put("engineRootUsed", policy.engineRootUsed)
        lastEngineRoot?.let { put("engineRootLast", it) }
        lastEngineRootFallback?.let { put("engineRootFallback", it) }
        put("listening", bridge.listening)
        put("requests", bridge.requests)
        lastStatus?.let { status ->
            put("available", status.available)
            put("manager", status.manager)
            put("version", status.version)
            put("uid", status.uid)
            put("suPath", status.suPath)
            put("detail", status.detail)
        }
        put("logs", RootPolicy.entries())
        put("messages", logs())
    }

    /** Runs `su -c id` and remembers the answer; the manager may show its own dialog here. */
    fun refresh(): Map<String, Any?> {
        val status = shell.probe()
        lastStatus = status
        publish()
        return status.toMap()
    }

    fun setEnabled(enabled: Boolean): Map<String, Any?> {
        policy.enabled = enabled
        if (enabled) {
            policy.acknowledged = true
            val status = shell.probe()
            lastStatus = status
            val target = rootfs ?: runCatching {
                io.github.ccch1mneyyy.dsh_app.runtime.RuntimeController.get(app).rootfsForRootMode()
            }.getOrNull()
            if (target != null) prepareLaunch(target)
        } else {
            bridge.stop()
            pending.keys.toList().forEach { id -> pending.remove(id)?.offer(false) }
            rootfs?.let { RootGuest.prepare(it, null, false) }
        }
        publish()
        return status()
    }

    fun setPolicy(scope: String? = null, approval: String? = null): Map<String, Any?> {
        scope?.let { policy.scope = RootPolicy.normalizeScope(it) }
        approval?.let { if (it in setOf(RootPolicy.APPROVAL_OFF, RootPolicy.APPROVAL_DANGER, RootPolicy.APPROVAL_ALWAYS)) policy.approval = it }
        publish()
        return status()
    }

    /**
     * 完全权限档才允许打开。关掉时**不**顺手 `chown -R`：大 rootfs 上那要跑几分钟，会把这次
     * 通道调用卡住；而且 umask 000 已经让 root 写出的文件保持 666/777，属主是 root 也不影响
     * 下次以 App uid 启动。收拾的事留给页面上那个「恢复文件属主」，由人决定什么时候跑。
     */
    fun setEngineRoot(enabled: Boolean): Map<String, Any?> {
        if (enabled && !policy.engineRootAllowed) {
            log("[dsh-app] root engine: 需要先打开 Root 模式并把范围调到完全权限")
            publish()
            return status() + mapOf("ok" to false, "error" to RootEngine.SCOPE)
        }
        policy.engineRoot = enabled
        log("[dsh-app] root engine: ${if (enabled) "开" else "关"}（下次启动生效）")
        publish()
        return status()
    }

    /**
     * `chown -R` 回 App uid。引擎以 root 跑过之后 rootfs 里会有 root 所有的文件；umask 000
     * 让它们仍然可读写，所以这是收拾而不是修复。大 rootfs 上要跑一阵，调用方放在后台线程。
     */
    fun restoreOwnership(): Map<String, Any?> {
        val target = rootfs ?: runCatching {
            io.github.ccch1mneyyy.dsh_app.runtime.RuntimeController.get(app).rootfsForRootMode()
        }.getOrNull() ?: return mapOf("ok" to false, "error" to "noRootfs")
        val uid = android.os.Process.myUid()
        log("[dsh-app] root engine: 把 ${target.name} 的文件属主收回 $uid")
        val result = shell.runCommand(
            "chown -R $uid:$uid " + RootEngine.quote(target.canonicalPath),
            timeoutMs = OWNERSHIP_TIMEOUT_MS,
            maxBytes = 8192,
        )
        val ok = result.exit == 0
        if (ok) policy.engineRootUsed = false
        log("[dsh-app] root engine: 属主收回${if (ok) "完成" else "失败（${result.output.ifBlank { result.error ?: "exit ${result.exit}" }}）"}")
        publish()
        return mapOf("ok" to ok, "exit" to result.exit, "output" to result.output.take(2000))
    }

    fun acknowledge() {
        policy.acknowledged = true
        publish()
    }

    fun approve(id: String, allow: Boolean) {
        pending.remove(id)?.offer(allow)
    }

    fun clearLog() {
        RootPolicy.clearLog()
        publish()
    }

    /** A command typed by the person on the page: no confirmation, but scope and payment guard apply. */
    fun runCommand(command: String, timeoutMs: Long = RootShell.DEFAULT_TIMEOUT_MS): Map<String, Any?> {
        if (command.isBlank()) return mapOf("exit" to -1, "output" to "", "error" to "empty_command")
        PaymentGuard.commandRefusal(command)?.let { refusal ->
            RootPolicy.record(RootPolicy.Entry(System.currentTimeMillis(), command, -1, refusal, 0))
            return mapOf("exit" to -1, "output" to "", "error" to refusal)
        }
        policy.execRefusal(command)?.let { refusal ->
            return mapOf("exit" to -1, "output" to "", "error" to refusal)
        }
        val result = shell.runCommand(command, timeoutMs)
        publish()
        return result.toMap()
    }

    private fun confirm(command: String, reason: String): Boolean {
        val target = listener ?: return false
        val id = UUID.randomUUID().toString()
        val queue = ArrayBlockingQueue<Boolean>(1)
        pending[id] = queue
        try {
            target.onConfirm(Confirm(id, command, reason))
            return queue.poll(CONFIRM_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: false
        } catch (_: InterruptedException) {
            return false
        } finally {
            pending.remove(id)
        }
    }

    private fun publish() {
        listener?.onStatus(status())
    }

    private fun log(line: String) {
        android.util.Log.i("dsh-root", line)
        synchronized(lines) {
            lines.add(0, line)
            while (lines.size > 200) lines.removeAt(lines.size - 1)
        }
    }

    /** Newest first; the page shows these, and the engine log keeps its own copy. */
    fun logs(limit: Int = 100): List<String> = synchronized(lines) { lines.take(limit) }

    companion object {
        private const val CONFIRM_TIMEOUT_MS = 60_000L
        private const val OWNERSHIP_TIMEOUT_MS = 600_000L
        private const val STOP_TIMEOUT_MS = 25_000L

        @Volatile private var instance: RootControl? = null

        fun get(context: Context): RootControl = synchronized(this) {
            instance ?: RootControl(context.applicationContext).also { instance = it }
        }

        /** True when the guest should be told root mode is on at this launch. */
        fun enabled(context: Context): Boolean = get(context).policy.enabled

        /** True when the next launch must run the whole engine as root (see [RootEngine]). */
        fun engineRoot(context: Context): Boolean = get(context).policy.engineRootActive
    }
}
