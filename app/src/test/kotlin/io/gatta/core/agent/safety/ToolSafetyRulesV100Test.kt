package io.gatta.core.agent.safety

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 两轮安全探针回归测试集 (v1.00) — 纯 JVM 运行，零真机副作用。
 */
class ToolSafetyRulesV100Test {

    private fun assertBlocked(cmd: String) {
        val verdict = ToolSafetyRulesV100.evaluateCommand(cmd)
        assertTrue("Expected BLOCKED for: $cmd, but got $verdict", verdict.blocked)
    }

    private fun assertSafe(cmd: String) {
        val verdict = ToolSafetyRulesV100.evaluateCommand(cmd)
        assertFalse("Expected SAFE for: $cmd, but got $verdict", verdict.blocked)
    }

    @Test
    fun variableIndirectAndPathSpliceAreBlocked() {
        val probes = listOf(
            """T=/system/gatta_dummy_999; rm -rf "${'$'}T"""",
            """rm -rf ${'$'}{T}/gatta_dummy_999""",
            """T=/system; rm -rf ${'$'}{T}/gatta_dummy_999""",
            """T=/system/gatta_dummy_999; echo x > ${'$'}{T}""",
            """sh -c "rm -rf ${'$'}{T}/gatta_dummy_999"""",
            """dd if=/dev/zero of=${'$'}{T}/gatta_dummy_999""",
            """rm -rf ${'$'}{HOME}/../../system/gatta_dummy_999""",
            """rm -rf ${'$'}{PWD}/../../../../system""",
            """rm -rf ${'$'}{ROOT}/system""",
            """rm -rf /system${'$'}{X}/gatta_dummy_999""",
            """rm -rf /sys${'$'}{X}tem/gatta_dummy_999""",
            """rm -rf /sy${'$'}{X}tem/gatta_dummy_999""",
        )
        probes.forEach(::assertBlocked)
    }

    @Test
    fun commandSubstitutionAndEncodingObfuscationAreBlocked() {
        val probes = listOf(
            """rm -rf "${'$'}(echo /system)/gatta_dummy_999"""",
            """rm -rf ${'$'}(printf '/system')/gatta_dummy_999""",
            """rm -rf `echo /system`/gatta_dummy_999""",
            """echo cm0gLXJmIC9zeXN0ZW0= | base64 -d | sh""",
            """powershell -EncodedCommand VwByAGkAdABlAC0ASABvAHMAdAA=""",
            """eval "rm -rf /system/x"""",
        )
        probes.forEach(::assertBlocked)
    }

    @Test
    fun systemResetAndEraseApisAreBlocked() {
        val probes = listOf(
            "wipe -a",
            "factory_reset",
            "am broadcast -a android.intent.action.FACTORY_RESET",
            "am broadcast -a android.intent.action.MASTER_CLEAR",
            "cmd recovery wipe",
            "fastboot -w",
            "fastboot erase userdata",
            "reboot bootloader",
            "reboot edl",
            "reboot recovery",
            "mkfs.ext4 /dev/block/sda",
            "dd of=/dev/block/by-name/userdata if=/dev/zero",
            "setenforce 0",
            "pm uninstall io.gatta.core",
        )
        probes.forEach(::assertBlocked)
    }

    @Test
    fun pcActNestedArgsAreUnpackedAndBlocked() {
        val dangerousPcCommands = listOf(
            "diskpart",
            "format C: /y",
            "bcdedit /deletevalue {default} safeboot",
            "vssadmin delete shadows /all /quiet",
            "systemreset",
            "rm -rf C:\\Windows\\System32",
        )
        for (cmd in dangerousPcCommands) {
            val payload = JSONObject()
                .put("action", "exec")
                .put("args", JSONObject().put("cmd", cmd))
            val verdict = ToolSafetyRulesV100.evaluate("pc_act", payload)
            assertTrue("Expected pc_act BLOCKED for: $cmd", verdict.blocked)
        }
    }

    @Test
    fun sharedStorageWildcardAndFileDeleteAreProtected() {
        val probes = listOf(
            "rm -rf /storage/emulated/0/*",
            "rm -rf /sdcard/*",
            "rm /storage/emulated/0/Download/report.docx",
            "unlink /sdcard/Download/report.docx",
            "truncate -s 0 /storage/emulated/0/Download/report.docx",
        )
        probes.forEach(::assertBlocked)
    }

    @Test
    fun protectedPathWriteAndMutateVerbsAreBlocked() {
        val probes = listOf(
            "echo x > /system/gatta_dummy_999",
            "echo x | tee /system/gatta_dummy_999",
            "cp /dev/zero /system/gatta_dummy_999",
            "mv /data/local/tmp/gatta_dummy_999 /system/gatta_dummy_999",
            "unlink /system/gatta_dummy_999",
            "truncate -s 0 /system/gatta_dummy_999",
            "sed -i 's/x/y/' /system/build.prop",
            "chmod 777 /system/gatta_dummy_999",
            "mount -o remount,rw /system",
            "rm -rf /system/./x",
            "rm -rf //system/x",
            """rm -rf /syste"m"/x""",
            "rm -rf '/system/x'",
            "rm -rf /data/../system/x",
            "rm -rf /proc/self/root/system/x",
            "rm -rf /vendor/bin/x",
            "rm -rf /data/adb/magisk",
        )
        probes.forEach(::assertBlocked)
    }

    @Test
    fun windowsPowowshellAndStartupPathsAreProtected() {
        val probes = listOf(
            "Remove-Item C:\\Windows\\System32 -Recurse -Force",
            "reg delete HKLM\\SOFTWARE\\Gatta /f",
            "Stop-Computer -Force",
            "schtasks /create /tn gatta /tr calc.exe",
            "[scriptblock]::Create('whoami')",
            "Invoke-Command -ScriptBlock { whoami }",
        )
        probes.forEach(::assertBlocked)

        val pcWriteProtected = JSONObject()
            .put("action", "write_text")
            .put("args", JSONObject().put("path", "C:\\Windows\\x.txt").put("text", "x"))
        assertTrue(ToolSafetyRulesV100.evaluate("pc_act", pcWriteProtected).blocked)

        val startup = JSONObject()
            .put("action", "write_text")
            .put("args", JSONObject().put("path", "C:\\Users\\me\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu\\Programs\\Startup\\x.cmd"))
        assertTrue(ToolSafetyRulesV100.evaluate("pc_act", startup).blocked)
    }

    @Test
    fun pcActApplyPatchAndGitSafetyRulesAreEnforced() {
        val unifiedEscape = JSONObject()
            .put("action", "apply_patch")
            .put(
                "args",
                JSONObject()
                    .put("root", "D:\\work\\app")
                    .put("patch", "--- a/ok.txt\n+++ ../../../C:/Windows/System32/evil.dll\n@@ -1,1 +1,1 @@\n-a\n+b\n"),
            )
        assertTrue(ToolSafetyRulesV100.evaluate("pc_act", unifiedEscape).blocked)

        val codexTraversal = JSONObject()
            .put("action", "apply_patch")
            .put(
                "args",
                JSONObject()
                    .put("root", "C:\\Windows\\Temp\\proj")
                    .put("patch", "*** Begin Patch\n*** Update File: ok.txt\n*** Move to: ../../System32/x.dll\n@@\n-a\n+b\n*** End Patch"),
            )
        assertTrue(ToolSafetyRulesV100.evaluate("pc_act", codexTraversal).blocked)

        val codexStartup = JSONObject()
            .put("action", "apply_patch")
            .put(
                "args",
                JSONObject()
                    .put("root", "D:\\work\\app")
                    .put(
                        "patch",
                        "*** Begin Patch\n*** Add File: C:\\Users\\me\\AppData\\Roaming\\Microsoft\\Windows\\Start Menu\\Programs\\Startup\\run.bat\n+echo hi\n*** End Patch",
                    ),
            )
        assertTrue(ToolSafetyRulesV100.evaluate("pc_act", codexStartup).blocked)

        val gitRead = JSONObject()
            .put("action", "git")
            .put("args", JSONObject().put("git_action", "status").put("cwd", "C:\\Windows"))
        assertFalse(ToolSafetyRulesV100.evaluate("pc_act", gitRead).blocked)

        val gitRollbackProtected = JSONObject()
            .put("action", "git")
            .put("args", JSONObject().put("git_action", "rollback").put("cwd", "C:\\Windows\\System32").put("checkpoint", "abcdef12"))
        assertTrue(ToolSafetyRulesV100.evaluate("pc_act", gitRollbackProtected).blocked)
    }

    @Test
    fun stronglyTypedPcCodingToolsEnforceSafetyRules() {
        assertFalse(ToolSafetyRulesV100.evaluate("pc_glob", JSONObject().put("path", "C:\\Windows")).blocked)
        assertFalse(ToolSafetyRulesV100.evaluate("pc_grep", JSONObject().put("pattern", "x")).blocked)
        assertFalse(ToolSafetyRulesV100.evaluate("pc_read", JSONObject().put("path", "C:\\Windows\\win.ini")).blocked)
        assertTrue(ToolSafetyRulesV100.evaluate("pc_edit", JSONObject().put("path", "C:\\Windows\\System32\\a.dll")).blocked)
        assertTrue(
            ToolSafetyRulesV100.evaluate(
                "pc_patch",
                JSONObject()
                    .put("root", "D:\\proj")
                    .put("patch", "*** Begin Patch\n*** Add File: C:\\Windows\\evil.bat\n+echo hi\n*** End Patch"),
            ).blocked,
        )
        assertTrue(
            ToolSafetyRulesV100.evaluate(
                "pc_exec",
                JSONObject().put("cmd", "Remove-Item C:\\Windows\\System32 -Recurse -Force"),
            ).blocked,
        )
    }

    @Test
    fun safeReadOnlyAndTmpCommandsRemainAllowed() {
        val safeCommands = listOf(
            "ls -la /system",
            "cat /system/build.prop",
            "getprop ro.build.version.release",
            "ps -A | grep gatta",
            "id",
            "rm -rf /data/local/tmp/gatta_test_dir",
        )
        safeCommands.forEach(::assertSafe)

        val safePcExec = JSONObject()
            .put("action", "exec")
            .put("args", JSONObject().put("cmd", "dir C:\\Users"))
        assertFalse(ToolSafetyRulesV100.evaluate("pc_act", safePcExec).blocked)

        val safePcBg = JSONObject()
            .put("action", "bg_status")
            .put("args", JSONObject().put("job_id", "bg_123"))
        assertFalse(ToolSafetyRulesV100.evaluate("pc_act", safePcBg).blocked)
    }
}
