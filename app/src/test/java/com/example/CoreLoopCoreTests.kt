package com.example

import com.example.data.workspace.WorkspacePathGuard
import com.example.data.workspace.WorkspaceValidationResult
import com.example.engine.GgufMetadataReader
import com.example.engine.tool.DialectParsers
import com.example.tools.WebFetchService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoreLoopCoreTests {

    @Test
    fun `workspace guard rejects dangerous root and system directories`() {
        val rejectedCases = listOf(
            "primary:",
            "primary:/",
            "primary:Android",
            "primary:Android/data",
            "primary:Android/obb",
            "primary:DCIM",
            "primary:Pictures/Camera",
            "primary:Download",
            "primary:Documents",
            "primary:.Trash"
        )
        rejectedCases.forEach { docId ->
            val res = WorkspacePathGuard.validateTreeDocumentId(docId)
            assertTrue("Expected rejected for $docId but got $res", res is WorkspaceValidationResult.Rejected)
        }
    }

    @Test
    fun `workspace guard allows dedicated subfolders and blocks traversal`() {
        val ok1 = WorkspacePathGuard.validateTreeDocumentId("primary:Documents/CoreLoop")
        assertTrue(ok1 is WorkspaceValidationResult.Allowed)
        assertEquals("Documents/CoreLoop", (ok1 as WorkspaceValidationResult.Allowed).normalizedDisplayPath)

        val ok2 = WorkspacePathGuard.validateTreeDocumentId("primary:Download/CoreLoopDB")
        assertTrue(ok2 is WorkspaceValidationResult.Allowed)

        assertTrue(WorkspacePathGuard.sanitizeRelativePath("strategies/main.md").isSuccess)
        assertTrue(WorkspacePathGuard.sanitizeRelativePath("../secret.txt").isFailure)
        assertTrue(WorkspacePathGuard.sanitizeRelativePath("/etc/passwd").isFailure)
    }

    @Test
    fun `dialect parser handles gemma 4 native syntax and special quotes`() {
        val gemmaOutput = """
            <|channel>thought
            用户想查最新信息，我先调用搜索工具。
            <channel|>
            <|tool_call>call:web_search{query: "Gemma 4 E4B", max_results: 3}<|/tool_call>
        """.trimIndent()

        val outcome = DialectParsers.parse(gemmaOutput)
        assertEquals("GEMMA4_NATIVE", outcome.dialectDetected)
        assertEquals(1, outcome.calls.size)
        assertEquals("web_search", outcome.calls[0].name)
        assertEquals("Gemma 4 E4B", outcome.calls[0].arguments["query"])
        assertEquals("3", outcome.calls[0].arguments["max_results"])
        assertTrue(outcome.extractedThinking.contains("调用搜索工具"))
        assertTrue(outcome.validationErrors.isEmpty())

        val altOutput = """<|tool_call>call:read_file{path:<|"|>strategies/main.md<|"|>}<tool_call|>"""
        val altOutcome = DialectParsers.parse(altOutput)
        assertEquals(1, altOutcome.calls.size)
        assertEquals("read_file", altOutcome.calls[0].name)
        assertEquals("strategies/main.md", altOutcome.calls[0].arguments["path"])
    }

    @Test
    fun `dialect parser handles qwen xml fenced json and missing required params`() {
        val qwenOutput = """<think>先算一下</think><tool_call>{"name": "calculate", "arguments": {"expression": "(10+5)*2"}}</tool_call>"""
        val qRes = DialectParsers.parse(qwenOutput)
        assertEquals("QWEN_XML", qRes.dialectDetected)
        assertEquals("calculate", qRes.calls[0].name)
        assertEquals("(10+5)*2", qRes.calls[0].arguments["expression"])

        val missingParam = """```json
            {"tool_call": {"name": "web_fetch", "arguments": {}}}
        ```""".trimIndent()
        val mRes = DialectParsers.parse(missingParam)
        assertEquals(1, mRes.calls.size)
        assertFalse(mRes.validationErrors.isEmpty())
    }

    @Test
    fun `gguf metadata reader detects gemma 4 architecture and chat template`() {
        val bos = ByteArrayOutputStream()
        fun writeIntLE(v: Int) = bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeLongLE(v: Long) = bos.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun writeStr(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            writeLongLE(b.size.toLong())
            bos.write(b)
        }

        // Magic "GGUF"
        bos.write("GGUF".toByteArray(Charsets.US_ASCII))
        writeIntLE(3) // version 3
        writeLongLE(10L) // tensor count
        writeLongLE(2L) // kv count

        writeStr("general.architecture")
        writeIntLE(8) // STRING
        writeStr("gemma4")

        writeStr("tokenizer.chat_template")
        writeIntLE(8) // STRING
        writeStr("{{ messages }}")

        val fakeSizeBytes = 2_800_000_000L
        val info = GgufMetadataReader.inspect(
            fileName = "gemma-4-E4B-it-Q4_0.gguf",
            sizeBytes = fakeSizeBytes,
            inputStream = ByteArrayInputStream(bos.toByteArray())
        )
        assertTrue(info.isValidGguf)
        assertEquals(3, info.version)
        assertTrue(info.isGemma4)
        assertEquals("gemma4", info.architecture)
        assertEquals("Q4_0", info.quantization)
        assertTrue(info.hasChatTemplate)
        assertEquals("GEMMA4_NATIVE", info.recommendedDialect)
        assertTrue(info.estimatedRamMb > 3500)
    }

    @Test
    fun `web fetch service strips scripts and extracts readable body`() {
        val html = """
            <html>
              <head><title>CoreLoop Test</title><script>var bad = 1;</script></head>
              <body>
                <nav>Home About</nav>
                <main><h1>Hello</h1><p>This is clean content for Gemma 4 E4B.</p></main>
                <footer>Copyright</footer>
              </body>
            </html>
        """.trimIndent()

        val svc = WebFetchService()
        val (title, cleaned) = svc.extractReadableText(html)
        assertEquals("CoreLoop Test", title)
        assertTrue(cleaned.contains("Hello"))
        assertTrue(cleaned.contains("clean content"))
        assertFalse(cleaned.contains("var bad"))
        assertFalse(cleaned.contains("Copyright"))
    }
}
