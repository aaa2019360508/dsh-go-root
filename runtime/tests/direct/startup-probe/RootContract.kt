package io.github.ccch1mneyyy.dsh_app.root

import android.content.Context
import java.io.File

// DshProcess reaches the root engine through these two classes. The probe runs as an
// ordinary UID and never calls su, so the real implementations (which spawn `su -c`)
// are replaced by a contract that answers "no root" and records nothing. The
// startup-policy cases only care which launch path DshProcess picks; a root launch is
// out of scope there and stays covered by the app's own unit tests.
object RootEngine {
    const val SU_MISSING = "suMissing"
    const val NOT_GRANTED = "notGranted"

    fun pidFile(context: Context): File = File(context.filesDir, "root-engine.pid")

    fun readPid(file: File?): Int? = null

    fun script(
        argv: List<String>,
        env: Map<String, String>,
        cwd: File,
        pidFile: File,
        onDrop: (String) -> Unit = {},
    ): String = ""

    fun command(suPath: String, script: String): List<String> = listOf(suPath, "-c", script)
}

class RootControl private constructor() {
    fun suPath(): String? = null

    fun canRoot(timeoutMs: Long = 12_000): Boolean = false

    fun stopRootEngine(enginePid: Int?, nodePid: Int?, rootfs: File? = null): Boolean = true

    fun killRootEngineIf(pid: Int, rootfs: File): Boolean = false

    fun rootEngineAlive(pid: Int): Boolean = false

    companion object {
        fun get(context: Context): RootControl = RootControl()
    }
}
