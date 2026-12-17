package io.gatta.core.agent.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpLaunchSpecTest {
    @Test
    fun splitsPlainCommandIntoArguments() {
        assertEquals(
            listOf("npx", "-y", "@modelcontextprotocol/server-filesystem", "/sdcard"),
            parseMcpCommandLine("npx -y @modelcontextprotocol/server-filesystem /sdcard"),
        )
    }

    @Test
    fun keepsSpacesInsideSingleQuotes() {
        assertEquals(
            listOf("node", "/data/a b/mcp server.js"),
            parseMcpCommandLine("node '/data/a b/mcp server.js'"),
        )
    }

    @Test
    fun keepsSpacesInsideDoubleQuotes() {
        assertEquals(listOf("echo", "a b"), parseMcpCommandLine("echo \"a b\""))
    }

    @Test
    fun handlesEscapedSpaceOutsideQuotes() {
        assertEquals(listOf("echo", "a b"), parseMcpCommandLine("echo a\\ b"))
    }

    @Test
    fun ignoresRepeatedWhitespaceAndBlankInput() {
        assertEquals(listOf("a", "b"), parseMcpCommandLine("   a \t b  "))
        assertTrue(parseMcpCommandLine("   ").isEmpty())
    }

    @Test
    fun parsesEnvironmentLinesAndDropsInvalidKeys() {
        val env = parseMcpEnvironment(
            "API_KEY=abc\n" +
                "# comment\n" +
                "\n" +
                "BAD-KEY=1\n" +
                "URL=http://127.0.0.1:9/mcp\n" +
                "  PADDED = value with space  \n"
        )
        assertEquals("abc", env["API_KEY"])
        assertEquals("http://127.0.0.1:9/mcp", env["URL"])
        assertEquals(" value with space", env["PADDED"])
        assertEquals(3, env.size)
    }

    @Test
    fun quotesOnlyWhenRequired() {
        assertEquals("abc", quoteForShell("abc"))
        assertEquals("/data/app/x.js", quoteForShell("/data/app/x.js"))
        assertEquals("'/data/app x/a.js'", quoteForShell("/data/app x/a.js"))
        assertEquals("''", quoteForShell(""))
    }

    @Test
    fun escapesSingleQuoteInsideSingleQuotedArgument() {
        assertEquals("'it'\\''s'", quoteForShell("it's"))
    }

    @Test
    fun scriptPrependsWorkDirAndEnvironmentThenExec() {
        val spec = McpStdioLaunchSpec(
            argv = listOf("node", "server.js"),
            environment = mapOf("A" to "1", "B" to "two words"),
            workDir = "/data/work",
            asRoot = false,
        )
        assertEquals(
            "cd /data/work && export A=1 && export B='two words' && exec node server.js",
            spec.script(),
        )
    }

    @Test
    fun emptySpecProducesEmptyScript() {
        assertTrue(McpStdioLaunchSpec.EMPTY.isEmpty())
        assertEquals("", McpStdioLaunchSpec.EMPTY.script())
    }
}
