package io.github.ccch1mneyyy.dsh_app.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shell text root mode hands to `su` when the whole engine runs as root (完全权限).
 *
 * These are string-level checks on purpose: the launch itself needs a phone with a working `su`,
 * but a wrong quote or a missing `exec` is exactly the kind of mistake that only shows up on a
 * device, where the engine silently starts at the app uid instead.
 */
class RootEngineTest {

    private val cwd = File("/data/user/0/io.github.ccch1mneyyy.dsh_app/files")
    private val pidFile = File(cwd, "root-engine/engine.pid")

    private fun script(
        argv: List<String> = listOf("/system/bin/sh", "-c", "echo hi"),
        env: Map<String, String> = mapOf("PATH" to "/system/bin", "HOME" to "/data/user/0/x/files"),
        dropped: MutableList<String> = mutableListOf(),
    ) = RootEngine.script(argv, env, cwd, pidFile, dropped::add)

    @Test fun startsWithUmaskSoRootFilesStayWritable() {
        // Turning the scope off must not leave a rootfs the App uid can no longer write.
        assertTrue(script().startsWith("umask 000\n"))
    }

    @Test fun cdFailsClosed() {
        assertTrue(script().contains("cd '/data/user/0/io.github.ccch1mneyyy.dsh_app/files' || exit 97"))
    }

    @Test fun environmentIsExportedWithSingleQuotes() {
        val text = script(env = mapOf("PATH" to "/system/bin:/system/xbin", "TZ" to "Asia/Shanghai"))
        assertTrue(text.contains("export PATH='/system/bin:/system/xbin'\n"))
        assertTrue(text.contains("export TZ='Asia/Shanghai'\n"))
    }

    @Test fun singleQuoteInsideAValueSurvives() {
        val text = script(env = mapOf("GREETING" to "it's fine"))
        assertTrue(text.contains("export GREETING='it'\\''s fine'\n"))
    }

    @Test fun aValueWithANewlineIsDroppedNotGuessed() {
        val dropped = mutableListOf<String>()
        val text = script(env = mapOf("KEY" to "line1\nline2", "PATH" to "/system/bin"), dropped = dropped)
        assertEquals(listOf("KEY"), dropped)
        assertFalse(text.contains("export KEY="))
        assertTrue(text.contains("export PATH='/system/bin'"))
    }

    @Test fun invalidNamesAreIgnored() {
        val text = script(env = mapOf("BAD NAME" to "x", "1BAD" to "y", "OK" to "z"))
        assertFalse(text.contains("BAD NAME"))
        assertFalse(text.contains("1BAD"))
        assertTrue(text.contains("export OK='z'"))
    }

    @Test fun pidIsRecordedThenTheCommandReplacesTheShell() {
        val text = script()
        val pid = text.indexOf("echo \$\$ > '/data/user/0/io.github.ccch1mneyyy.dsh_app/files/root-engine/engine.pid'")
        val exec = text.indexOf("exec ")
        assertTrue("pid file is written before exec", pid in 0 until exec)
        // exec matters: the recorded pid has to be PRoot itself, or the stop path signals a dead shell.
        assertTrue(text.substring(exec).startsWith("exec '/system/bin/sh' '-c' 'echo hi'"))
    }

    @Test fun commandIsOneSuInvocation() {
        assertEquals(listOf("/system/xbin/su", "-c", "script"), RootEngine.command("/system/xbin/su", "script"))
    }

    @Test fun stopGoesTermThenQuitThenKill() {
        val text = RootEngine.stopScript(enginePid = 1234, nodePid = 1235)
        val term = text.indexOf("kill -TERM 1235")
        val quit = text.indexOf("kill -QUIT 1234")
        val kill = text.indexOf("kill -KILL 1234 1235")
        assertTrue(term in 0 until quit)
        assertTrue(quit in 0 until kill)
        assertTrue(text.trimEnd().endsWith("exit 0"))
    }

    @Test fun stopWaitsForTheGracefulExitBeforeQuittingProot() {
        // PRoot's SIGQUIT kills tracees outright, so DSH has to be given its chance first.
        val text = RootEngine.stopScript(enginePid = 99, nodePid = 100)
        assertTrue(text.contains("while [ \$i -lt 40 ] && [ -d /proc/99 ]"))
    }

    @Test fun stopOnlyTermsAGuestThatStillNamesTheRootfs() {
        // The guest pid file outlives a crash and pids are reused: a uid-0 TERM to a stranger
        // would be as bad as a uid-0 kill. PRoot's QUIT below is unconditional.
        val text = RootEngine.stopScript(enginePid = 11, nodePid = 12, rootfs = File("/data/user/0/x/files/runtime/rootfs"))
        val guard = text.indexOf("if grep -qaF '/data/user/0/x/files/runtime/rootfs' /proc/12/cmdline")
        val term = text.indexOf("kill -TERM 12")
        assertTrue(guard in 0 until term)
        assertTrue(text.contains("kill -QUIT 11"))
    }

    @Test fun stopWithoutPidsIsHarmless() {
        val text = RootEngine.stopScript(null, null)
        assertFalse(text.contains("kill -"))
        assertTrue(text.endsWith("exit 0\n"))
    }

    @Test fun stopWithOnlyTheEnginePidStillKillsIt() {
        val text = RootEngine.stopScript(enginePid = 7, nodePid = null)
        assertTrue(text.contains("kill -QUIT 7"))
        assertTrue(text.contains("kill -KILL 7"))
    }

    @Test fun quoteRefusesWhatAShellCannotCarry() {
        for (bad in listOf("a\nb", "a\rb", "a\u0000b")) {
            val failed = runCatching { RootEngine.quote(bad) }.isFailure
            assertTrue("quote(${bad.replace("\n", "\\n")}) must fail", failed)
        }
    }

    @Test fun engineRootNeedsFullScope() {
        assertTrue(RootPolicy.engineRootAllowedFor(enabled = true, scope = RootPolicy.SCOPE_FULL))
        assertFalse(RootPolicy.engineRootAllowedFor(enabled = false, scope = RootPolicy.SCOPE_FULL))
        assertFalse(RootPolicy.engineRootAllowedFor(enabled = true, scope = RootPolicy.SCOPE_WRITE))
        assertFalse(RootPolicy.engineRootAllowedFor(enabled = true, scope = RootPolicy.SCOPE_READ))
        // An unknown value falls back to read-write, which is not enough for a root engine.
        assertFalse(RootPolicy.engineRootAllowedFor(enabled = true, scope = "whatever"))
    }

    @Test fun aLeftoverEngineIsCheckedInsideSuNotByThisUid() {
        // The App uid cannot read /proc/<pid>/cmdline of a uid-0 process (SELinux): a Kotlin-side
        // check would always answer "not ours" and leave the old engine holding the port.
        val text = RootEngine.killIfEngineScript(4321, File("/data/user/0/io.github.ccch1mneyyy.dsh_app/files/runtime/rootfs"))
        assertTrue(text.startsWith("if grep -qaF '/data/user/0/io.github.ccch1mneyyy.dsh_app/files/runtime/rootfs' /proc/4321/cmdline"))
        // Only the pid whose command line still names the rootfs is killed: pids are reused.
        assertTrue(text.contains("then kill -KILL 4321"))
        assertTrue(text.endsWith("exit 0\n"))
    }

    @Test fun aliveIsAlsoAskedThroughSu() {
        assertEquals("[ -d /proc/77 ] && echo alive\nexit 0\n", RootEngine.aliveScript(77))
    }

    @Test fun readPidRejectsGarbageAndPidOne() {
        val file = File.createTempFile("engine", ".pid").apply { deleteOnExit() }
        for (text in listOf("", "abc", "0", "1", "-5")) {
            file.writeText(text)
            assertEquals("'$text' is not a usable pid", null, RootEngine.readPid(file))
        }
        file.writeText("12345\n")
        assertEquals(12345, RootEngine.readPid(file))
        assertEquals(null, RootEngine.readPid(null))
        assertEquals(null, RootEngine.readPid(File("/nonexistent/engine.pid")))
    }
}
