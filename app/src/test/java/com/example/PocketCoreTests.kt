package com.example

import androidx.test.core.app.ActivityScenario
import com.example.data.hf.HuggingFaceClient
import com.example.engine.GgufMetadataReader
import com.example.engine.LlamaResidentManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PocketCoreTests {

    @Test
    fun mainActivityLaunchesWithoutCrash() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.isFinishing)
            }
        }
    }

    @Test
    fun ggufReaderDetectsGemma4AndQuant() {
        val name = "gemma-4-E4B-it-Q4_0.gguf"
        val info = GgufMetadataReader.inspect(name, 2_800L * 1024L * 1024L, null)
        assertTrue(info.isGemma4)
        assertEquals("Q4_0", info.quantization)
        assertTrue(info.estimatedRamMb > 2800)
    }

    @Test
    fun extractThinkingParsesThinkAndThoughtTags() {
        val (think1, body1) = LlamaResidentManager.extractThinking("<think>先分析问题</think>这是最终回答。")
        assertEquals("先分析问题", think1)
        assertEquals("这是最终回答。", body1)

        val (think2, body2) = LlamaResidentManager.extractThinking("<|channel>thought\nstep 1\n<channel|>OK")
        assertEquals("step 1", think2)
        assertEquals("OK", body2)
    }

    @Test
    fun trimStopsTruncatesAtFirstStopWord() {
        val cleaned = LlamaResidentManager.trimStops(
            "你好，有什么可以帮你？<|im_end|>多余文本",
            listOf("<|im_end|>", "</s>")
        )
        assertEquals("你好，有什么可以帮你？", cleaned)
    }

    @Test
    fun curatedPresetsHaveValidHttpsUrls() {
        assertTrue(HuggingFaceClient.CURATED_PRESETS.isNotEmpty())
        HuggingFaceClient.CURATED_PRESETS.forEach { preset ->
            assertTrue(preset.downloadUrl.startsWith("https://huggingface.co/"))
            assertTrue(preset.fileName.endsWith(".gguf"))
        }
    }

    @Test
    fun thinkingSupportAndUnclosedChannelStripWork() {
        assertTrue(GgufMetadataReader.detectThinkingSupport("Qwen3-1.7B", "qwen3.gguf", "qwen3", ""))
        assertTrue(GgufMetadataReader.detectThinkingSupport("Custom", "m.gguf", "llama", "{% if enable_thinking %}<think>{% endif %}"))
        assertFalse(GgufMetadataReader.detectThinkingSupport("Llama-3.2-1B", "llama3.2.gguf", "llama", "<|begin_of_text|>"))

        val (think, body) = LlamaResidentManager.extractThinking("<|channel>thought\n正在思考但未闭合")
        assertEquals("正在思考但未闭合", think)
        assertEquals("", body)
        assertEquals(60_000, LlamaResidentManager.MAX_CONTEXT_SIZE)
        assertEquals(60_000, LlamaResidentManager.MAX_MAX_TOKENS)
    }

    @Test
    fun webToolsExtractReadableHtmlAndBlockLocalUrls() {
        assertTrue(com.example.tools.WebToolsService.validatePublicHttpUrl("http://127.0.0.1:8080") != null)
        assertTrue(com.example.tools.WebToolsService.validatePublicHttpUrl("file:///etc/passwd") != null)
        val page = com.example.tools.WebToolsService.extractReadableHtml(
            "https://example.com",
            "<html><head><title>测试页</title></head><body><script>bad()</script><nav>菜单</nav><article><h1>标题</h1><p>正文内容在这里。</p></article></body></html>",
            500
        )
        assertEquals("测试页", page.title)
        assertTrue(page.content.contains("正文内容在这里"))
        assertFalse(page.content.contains("bad()"))
        assertFalse(page.content.contains("菜单"))
    }

    @Test
    fun coreToolsHighPrecisionMathAndSystemTimeWork() {
        assertEquals("0.3", com.example.tools.CoreBuiltInToolsService.evaluateHighPrecision("0.1 + 0.2"))
        assertEquals("120", com.example.tools.CoreBuiltInToolsService.evaluateHighPrecision("fact(5)"))
        assertEquals("15", com.example.tools.CoreBuiltInToolsService.evaluateHighPrecision("(3 + 2) * 3"))
        assertEquals("12", com.example.tools.CoreBuiltInToolsService.evaluateHighPrecision("sqrt(144)"))
        assertEquals("2.50", com.example.tools.CoreBuiltInToolsService.evaluateHighPrecision("5 / 2", scale = 2))
        assertEquals("0.5", com.example.tools.CoreBuiltInToolsService.evaluateHighPrecision("2^-1"))

        val t = com.example.tools.CoreBuiltInToolsService.getSystemTimeJson("UTC")
        assertEquals("UTC", t.getString("timezone"))
        assertTrue(t.getString("date").matches(Regex("""\d{4}-\d{2}-\d{2}""")))
        assertTrue(t.getString("weekday_cn").startsWith("星期"))
    }

    @Test
    fun workspacePathGuardBlocksDangerAndEnforcesBLayer() {
        assertTrue(com.example.data.workspace.WorkspacePathGuard.checkDangerousTreeDocId("primary:") != null)
        assertTrue(com.example.data.workspace.WorkspacePathGuard.checkDangerousTreeDocId("primary:Android/data") != null)
        assertTrue(com.example.data.workspace.WorkspacePathGuard.checkDangerousTreeDocId("primary:Download") != null)
        assertEquals(null, com.example.data.workspace.WorkspacePathGuard.checkDangerousTreeDocId("primary:CoreLoopWorkspace"))

        assertTrue(com.example.data.workspace.WorkspacePathGuard.normalizeRelativePath("../secret.txt").isFailure)
        assertTrue(com.example.data.workspace.WorkspacePathGuard.normalizeRelativePath("/etc/passwd").isFailure)
        assertEquals("b0/notes/a.txt", com.example.data.workspace.WorkspacePathGuard.normalizeRelativePath("b0/notes/a.txt").getOrNull())
        assertEquals("b0", com.example.data.workspace.WorkspacePathGuard.extractBFolder("b0/notes/a.txt"))

        assertEquals("读书笔记", com.example.data.workspace.WorkspacePathGuard.validateBFolderName(" 读书笔记 ").getOrNull())
        assertTrue(com.example.data.workspace.WorkspacePathGuard.validateBFolderName("b0/sub").isFailure)
        assertTrue(com.example.data.workspace.WorkspacePathGuard.validateBFolderName("../escape").isFailure)
        assertTrue(com.example.data.workspace.WorkspacePathGuard.validateBFolderName("").isFailure)

        assertEquals("notes", com.example.data.workspace.WorkspacePathGuard.categoryForFile("memo.txt"))
        assertEquals("src", com.example.data.workspace.WorkspacePathGuard.categoryForFile("main.py"))
        assertEquals("data", com.example.data.workspace.WorkspacePathGuard.categoryForFile("table.csv"))
    }

    @Test
    fun attachmentProcessorExtractsTextAndRoundTripsBadges() {
        val (txt, note) = com.example.data.attachments.AttachmentProcessor.extractFileText(
            name = "hello.kt",
            ext = "kt",
            mime = "text/plain",
            rawBytes = "fun main() = println(\"hi\")".toByteArray()
        )
        assertTrue(txt.contains("fun main()"))
        assertTrue(note.contains("文本"))

        val (pdfTxt, pdfNote) = com.example.data.attachments.AttachmentProcessor.extractFileText(
            name = "doc.pdf",
            ext = "pdf",
            mime = "application/pdf",
            rawBytes = "%PDF-1.4".toByteArray()
        )
        assertEquals("", pdfTxt)
        assertTrue(pdfNote.contains("PDF"))

        val encoded = com.example.data.attachments.ChatAttachmentBadge.encodeList(
            listOf(com.example.data.attachments.ChatAttachmentBadge(kind = "image", name = "pic.jpg", width = 800, height = 600))
        )
        val decoded = com.example.data.attachments.ChatAttachmentBadge.decodeList(encoded)
        assertEquals(1, decoded.size)
        assertEquals("image", decoded[0].kind)
        assertEquals("pic.jpg", decoded[0].name)
        assertEquals(800, decoded[0].width)
    }

    @Test
    fun wsCreateProjectRequiresNameAndDescription() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = (ctx as CoreLoopApp).container.database
        val ws = com.example.data.workspace.SafWorkspaceManager(
            context = ctx,
            workspaceDao = db.workspaceDao(),
            settingsStore = ctx.container.settingsStore,
            diagnostics = ctx.container.diagnostics
        )
        val svc = com.example.tools.WorkspaceToolsService(ws)
        val handler = svc.buildHandlers(onActivity = {}).getValue(com.example.tools.WorkspaceToolsService.TOOL_CREATE_PROJECT)

        val missingDesc = org.json.JSONObject(handler.invoke("""{"name":"b0","description":""}"""))
        assertEquals("need_user_input", missingDesc.optString("status"))

        val missingName = org.json.JSONObject(handler.invoke("""{"name":"","description":"测试项目"}"""))
        assertEquals("need_user_input", missingName.optString("status"))
    }

    @Test
    fun wsDeleteCancelsWhenConfirmationDeniedAndDefaultQuotaIs10Gb() {
        assertEquals(10f, com.example.data.local.PocketSettings().backupQuotaGb, 0.001f)
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = (ctx as CoreLoopApp).container.database
        val ws = com.example.data.workspace.SafWorkspaceManager(
            context = ctx,
            workspaceDao = db.workspaceDao(),
            settingsStore = ctx.container.settingsStore,
            diagnostics = ctx.container.diagnostics
        )
        var promptedPath = ""
        var promptedBRoot = false
        val handler = com.example.tools.WorkspaceToolsService(ws).buildHandlers(
            onActivity = {},
            confirmDeleteIfNeeded = { path, isBRoot ->
                promptedPath = path
                promptedBRoot = isBRoot
                false
            }
        ).getValue(com.example.tools.WorkspaceToolsService.TOOL_DELETE)

        val res = org.json.JSONObject(handler.invoke("""{"path":"b0"}"""))
        assertEquals("cancelled", res.optString("status"))
        assertEquals("b0", promptedPath)
        assertTrue(promptedBRoot)
    }

    @Test
    fun cancellableToolStreamParsesToolCallsAndTimings() {
        val ev1 = net.ladenthin.llama.CancellableToolStream.parseSseEvent(
            """{"choices":[{"delta":{"content":"你好","reasoning_content":"思考","tool_calls":[{"index":0,"id":"c1","function":{"name":"ws_write","arguments":"{\"path\":"}}]}}],"timings":{"prompt_ms":120.5,"predicted_ms":300.0,"predicted_n":12,"predicted_per_second":40.0}}"""
        )
        assertEquals("你好", ev1.contentDelta)
        assertEquals("思考", ev1.reasoningDelta)
        assertEquals(1, ev1.toolCallDeltas.size)
        assertEquals("c1", ev1.toolCallDeltas[0].id)
        assertEquals("ws_write", ev1.toolCallDeltas[0].name)
        assertEquals(12, ev1.predictedN)
        assertEquals(40.0f, ev1.predictedPerSecond ?: 0f, 0.01f)
    }

    @Test
    fun normalizeRelativeForRootHandlesHarmlessPrefixesAndStillBlocksEscape() {
        val norm = com.example.data.workspace.SafWorkspaceManager.Companion::normalizeRelativeForRoot
        assertEquals("type/a.txt", norm("/type/a.txt", "MyWS").getOrNull())
        assertEquals("type/a.txt", norm("./type/a.txt", "MyWS").getOrNull())
        assertEquals("type/a.txt", norm("a0/type/a.txt", "MyWS").getOrNull())
        assertEquals("type/a.txt", norm("MyWS/type/a.txt", "MyWS").getOrNull())
        assertEquals("type/sub/a.txt", norm("a0\\type\\sub\\a.txt", "MyWS").getOrNull())
        assertTrue(norm("../secret.txt", "MyWS").isFailure)
        assertTrue(norm("/etc/passwd", "MyWS").isFailure)
        assertTrue(norm("/sdcard/Download/a.txt", "MyWS").isFailure)
    }

    @Test
    fun mergeToolCallDeltaPreventsDuplicateNameAndFullJsonResend() {
        val map = mutableMapOf<Int, net.ladenthin.llama.CancellableToolStream.ToolCallAcc>()
        net.ladenthin.llama.CancellableToolStream.mergeToolCallDelta(
            map,
            net.ladenthin.llama.CancellableToolStream.ToolCallDelta(0, "c1", "ws_", "{\"path\":\"type/")
        )
        net.ladenthin.llama.CancellableToolStream.mergeToolCallDelta(
            map,
            net.ladenthin.llama.CancellableToolStream.ToolCallDelta(0, "c2", "ws_write", "{\"path\":\"type/a.txt\"}")
        )
        net.ladenthin.llama.CancellableToolStream.mergeToolCallDelta(
            map,
            net.ladenthin.llama.CancellableToolStream.ToolCallDelta(0, "", "ws_write", "{\"path\":\"type/a.txt\"}")
        )
        val calls = net.ladenthin.llama.CancellableToolStream.finalizeToolCalls(map)
        assertEquals(1, calls.size)
        assertEquals("c1", calls[0].id)
        assertEquals("ws_write", calls[0].name)
        assertEquals("{\"path\":\"type/a.txt\"}", calls[0].argumentsJson)
    }

    @Test
    fun workspaceToolsRejectMalformedJsonAndLogHonestFailure() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = (ctx as CoreLoopApp).container.database
        val ws = com.example.data.workspace.SafWorkspaceManager(
            context = ctx,
            workspaceDao = db.workspaceDao(),
            settingsStore = ctx.container.settingsStore,
            diagnostics = ctx.container.diagnostics
        )
        val events = mutableListOf<String>()
        val handlers = com.example.tools.WorkspaceToolsService(ws).buildHandlers(
            onActivity = { events.add(it.summary) }
        )
        val writeRes = org.json.JSONObject(handlers.getValue(com.example.tools.WorkspaceToolsService.TOOL_WRITE).invoke("{bad json"))
        assertTrue(writeRes.optString("error").contains("JSON"))
        assertTrue(events.last().startsWith("✗"))

        val readBlank = org.json.JSONObject(handlers.getValue(com.example.tools.WorkspaceToolsService.TOOL_READ).invoke("""{"path":""}"""))
        assertTrue(readBlank.optString("error").isNotBlank())
        assertTrue(events.last().startsWith("✗"))
    }

    @Test
    fun stripExecutionFooterRemovesOldAndNewBadges() {
        assertEquals(
            "已完成检查。",
            com.example.ui.PocketViewModel.stripExecutionFooter("已完成检查。\n\n> 工具记录：新建项目：type")
        )
        assertEquals(
            "写入完成。",
            com.example.ui.PocketViewModel.stripExecutionFooter("写入完成。\n\n> 实际执行：✓ 写入：a.txt (12B)")
        )
        assertEquals(
            "普通回复",
            com.example.ui.PocketViewModel.stripExecutionFooter("普通回复")
        )
    }

    @Test
    fun executionWatchdogAbortsOnlyOnLongIdleWithActiveError() {
        var clock = 1_000L
        val wd = com.example.engine.ExecutionWatchdog(longIdleAbortMs = 90_000L, nowMs = { clock })
        wd.start("预填充")

        // Very long active run (10 minutes) with periodic progress must NEVER abort.
        repeat(10) {
            clock += 60_000L
            wd.recordActivity("生成中")
            assertFalse(wd.shouldAbort())
        }

        // Long idle (120s) WITHOUT any error must NOT abort.
        clock += 120_000L
        assertFalse(wd.shouldAbort())
        assertTrue(wd.snapshot().phase.contains("无报错"))

        // Error recorded while already idle >= 90s MUST trigger abort.
        wd.recordError("SAF write failed")
        assertTrue(wd.shouldAbort())

        // Progress clears error and resets idle timer so task keeps running.
        wd.clearErrorsOnProgress()
        wd.recordActivity("重试成功")
        clock += 10_000L
        assertFalse(wd.shouldAbort())
    }

    @Test
    fun taskPlanCacheTracksMultiStepProgressAndRemainingPrompt() {
        val cache = com.example.tools.TaskPlanCache()
        val svc = com.example.tools.TaskPlanToolsService(cache)
        val events = mutableListOf<String>()
        val handlers = svc.buildHandlers(sessionId = "s1", onActivity = { events.add(it.summary) })

        val setRes = org.json.JSONObject(
            handlers.getValue(com.example.tools.TaskPlanToolsService.TOOL_PLAN_SET)
                .invoke("""{"steps":["搜索文章","汇总并写入 type/ai.txt"]}""")
        )
        assertEquals("ok", setRes.optString("status"))
        assertTrue(cache.getPlan("s1")?.hasRemaining == true)

        val updRes = org.json.JSONObject(
            handlers.getValue(com.example.tools.TaskPlanToolsService.TOOL_PLAN_UPDATE)
                .invoke("""{"index":1,"status":"done","note":"找到4条"}""")
        )
        assertEquals("ok", updRes.optString("status"))
        val plan = cache.getPlan("s1")!!
        assertEquals(1, plan.completedCount)
        assertTrue(plan.hasRemaining)
        assertTrue(plan.remainingPromptText().contains("汇总并写入 type/ai.txt"))
        assertTrue(plan.compactStatusLine().contains("1/2"))

        handlers.getValue(com.example.tools.TaskPlanToolsService.TOOL_PLAN_UPDATE)
            .invoke("""{"index":2,"status":"done"}""")
        assertFalse(cache.getPlan("s1")!!.hasRemaining)

        val badRes = org.json.JSONObject(
            handlers.getValue(com.example.tools.TaskPlanToolsService.TOOL_PLAN_SET).invoke("{bad")
        )
        assertTrue(badRes.optString("error").isNotBlank())
    }

    @Test
    fun patchInferenceJsonSetsUnlimitedTokensAndMinP() {
        val patched = org.json.JSONObject(
            net.ladenthin.llama.CancellableToolStream.patchInferenceJson(
                """{"n_predict":384,"max_tokens":384,"temperature":0.7}""",
                unlimitedTokens = true,
                minP = 0.05f
            )
        )
        assertEquals(-1, patched.getInt("n_predict"))
        assertFalse(patched.has("max_tokens"))
        assertEquals(0.05, patched.getDouble("min_p"), 0.001)
    }

    @Test
    fun unifiedToolCallAdapterDetectsDialectsAndParsesFallbacks() {
        val adapter = com.example.engine.UnifiedToolCallAdapter
        assertEquals(
            com.example.engine.ModelToolDialect.HERMES_XML,
            adapter.detectDialect("llama", "Hermes-3-Llama-3.1-8B", "Hermes-3-Llama-3.1-8B-Q5_K_M.gguf")
        )
        assertEquals(
            com.example.engine.ModelToolDialect.HERMES_XML,
            adapter.detectDialect("qwen3", "Qwen3-8B", "qwen3-8b.gguf")
        )
        assertEquals(
            com.example.engine.ModelToolDialect.MISTRAL_CALLS,
            adapter.detectDialect("llama", "Mistral-7B", "mistral-7b-instruct.gguf")
        )
        assertEquals(
            com.example.engine.ModelToolDialect.LLAMA3_PYTHON,
            adapter.detectDialect("llama", "Llama-3.1-8B-Instruct", "llama-3.1-8b.gguf")
        )
        assertEquals(
            com.example.engine.ModelToolDialect.GEMMA_NATIVE,
            adapter.detectDialect("gemma4", "Gemma-4-E4B-It", "gemma-4-E4B-it-Q4_0.gguf")
        )

        val known = setOf("ws_list", "ws_write", "web_search")

        val hermes = adapter.extractFallbackToolCalls(
            "好的，我来查询。\n<tool_call>{\"name\":\"ws_list\",\"arguments\":{\"path\":\"type\"}}</tool_call>",
            known
        )
        assertEquals(1, hermes.toolCalls.size)
        assertEquals("ws_list", hermes.toolCalls[0].name)
        assertEquals("好的，我来查询。", hermes.cleanedText)

        val mistral = adapter.extractFallbackToolCalls(
            "[TOOL_CALLS] [{\"name\":\"web_search\",\"arguments\":{\"query\":\"AI\"}}]",
            known
        )
        assertEquals(1, mistral.toolCalls.size)
        assertEquals("web_search", mistral.toolCalls[0].name)

        val llama3 = adapter.extractFallbackToolCalls(
            "<|python_tag|>{\"name\":\"ws_write\",\"parameters\":{\"path\":\"type/a.txt\",\"content\":\"hi\"}}",
            known
        )
        assertEquals(1, llama3.toolCalls.size)
        assertEquals("ws_write", llama3.toolCalls[0].name)

        val fnTag = adapter.extractFallbackToolCalls(
            "<function=ws_list>{\"path\":\"\"}</function>",
            known
        )
        assertEquals(1, fnTag.toolCalls.size)
        assertEquals("ws_list", fnTag.toolCalls[0].name)

        val unknownFence = adapter.extractFallbackToolCalls(
            "示例：\n```json\n{\"name\":\"not_a_real_tool\",\"arguments\":{}}\n```",
            known
        )
        assertTrue(unknownFence.toolCalls.isEmpty())
    }

    @Test
    fun cloudModelCatalogHasTenPopularModelsIncludingGeminiAndRoundTripsKeys() {
        val models = com.example.data.cloud.CloudModelCatalog.MODELS
        assertEquals(10, models.size)
        assertTrue(models.any { it.provider == com.example.data.cloud.CloudProvider.GEMINI })
        assertTrue(models.map { it.id }.toSet().size == 10)

        val json = com.example.data.cloud.CloudModelCatalog.encodeKeys(
            mapOf("GEMINI" to "test_key_1", "OPENAI" to "   ")
        )
        val decoded = com.example.data.cloud.CloudModelCatalog.decodeKeys(json)
        assertEquals("test_key_1", decoded["GEMINI"])
        assertFalse(decoded.containsKey("OPENAI"))
    }

    @Test
    fun cancellableToolStreamParsesPromptN() {
        val ev = net.ladenthin.llama.CancellableToolStream.parseSseEvent(
            """{"choices":[{"delta":{"content":"ok"}}],"timings":{"prompt_n":245,"predicted_n":12,"predicted_per_second":20.0}}"""
        )
        assertEquals(245, ev.promptN)
        assertEquals(12, ev.predictedN)
    }

    @Test
    fun formatBytesExactShowsBytesKbMbGbAccurately() {
        val fmt = com.example.data.workspace.SafWorkspaceManager.Companion::formatBytesExact
        assertEquals("0 B", fmt(0L))
        assertEquals("512 B", fmt(512L))
        assertEquals("12.5 KB", fmt(12_800L))
        assertEquals("1.25 MB", fmt((1.25 * 1024 * 1024).toLong()))
        assertEquals("2.50 GB", fmt((2.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun webToolsValidatePublicUrlBlocksCgnatZeroInternalAndIpv6Ula() {
        val check = com.example.tools.WebToolsService.Companion::validatePublicHttpUrl
        assertTrue(check("http://100.64.0.1/status") != null)
        assertTrue(check("http://0.0.0.0/") != null)
        assertTrue(check("http://metadata.google.internal/") != null)
        assertTrue(check("http://[fc00::1]/") != null)
        assertTrue(check("http://[fd12:3456::1]/") != null)
    }

    @Test
    fun cloudKeyCryptoDecryptReturnsLegacyPlaintextUnchanged() {
        val legacy = """{"GEMINI":"legacy-key-123"}"""
        assertEquals(legacy, com.example.data.cloud.CloudKeyCrypto.decrypt(legacy))
        assertEquals("", com.example.data.cloud.CloudKeyCrypto.decrypt(""))
    }

    @Test
    fun engineDiagnosticsCapsReadRecentLogsTo40Lines() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val diag = com.example.data.local.EngineDiagnostics(ctx)
        diag.clearLogs()
        repeat(65) { i -> diag.log("TEST", "line_$i") }
        val recent = diag.readRecentLogs()
        val lines = recent.lines().filter { it.isNotBlank() }
        assertTrue("Expected <= 40 lines, got ${lines.size}", lines.size <= 40)
        assertTrue(recent.contains("line_64"))
        assertFalse(recent.contains("line_0]"))
        diag.clearLogs()
    }

    @Test
    fun appStringsSupportsChineseAndEnglish() {
        val zh = com.example.ui.AppStrings.forLanguage(com.example.ui.AppLanguage.ZH)
        val en = com.example.ui.AppStrings.forLanguage(com.example.ui.AppLanguage.EN)
        assertEquals("设置", zh.settingsTitle)
        assertEquals("Settings", en.settingsTitle)
        assertTrue(zh.backupUsageLine("12.5 KB", "10 GB", 2).contains("2 份快照"))
        assertTrue(en.backupUsageLine("12.5 KB", "10 GB", 2).contains("2 snapshots"))
    }

    @Test
    fun unifiedToolCallAdapterDetectsDialectFromChatTemplate() {
        val adapter = com.example.engine.UnifiedToolCallAdapter
        assertEquals(
            com.example.engine.ModelToolDialect.HERMES_XML,
            adapter.detectDialect("llama", "CustomModel", "custom.gguf", "wrap calls in <tool_call></tool_call>")
        )
        assertEquals(
            com.example.engine.ModelToolDialect.MISTRAL_CALLS,
            adapter.detectDialect("llama", "CustomModel", "custom.gguf", "prefix with [TOOL_CALLS]")
        )
        assertEquals(
            com.example.engine.ModelToolDialect.LLAMA3_PYTHON,
            adapter.detectDialect("llama", "CustomModel", "custom.gguf", "emit <|python_tag|> json")
        )
    }

    @Test
    fun hermesHistoryReconstructionPreservesToolCallsAcrossTurns() {
        val adapter = com.example.engine.UnifiedToolCallAdapter
        val trace = listOf(
            com.example.engine.ToolExecutionRecord(
                id = "call_1",
                name = "ws_list",
                argumentsJson = """{"path":"type"}""",
                resultCompact = """{"entries":[{"name":"a.txt"}]}"""
            )
        )
        val encoded = adapter.encodeToolTraceJson(trace)
        assertTrue(encoded.contains("ws_list"))

        // When template lacks native tool_calls rendering (typical ChatML/Hermes GGUF),
        // history must reconstruct <tool_call> + <tool_response> + final reply cleanly.
        val rebuiltFallback = adapter.buildHistoryMessagesForAssistantTurn(
            dialect = com.example.engine.ModelToolDialect.HERMES_XML,
            chatTemplate = "{% for m in messages %}<|im_start|>{{ m.role }}\n{{ m.content }}<|im_end|>{% endfor %}",
            cleanedFinalText = "type 目录下有 a.txt。",
            toolTraceJson = encoded
        )
        assertEquals(3, rebuiltFallback.size)
        assertEquals("assistant", rebuiltFallback[0].role)
        assertTrue(rebuiltFallback[0].content.contains("<tool_call>"))
        assertTrue(rebuiltFallback[0].content.contains("ws_list"))
        assertEquals("user", rebuiltFallback[1].role)
        assertTrue(rebuiltFallback[1].content.contains("<tool_response>"))
        assertEquals("assistant", rebuiltFallback[2].role)
        assertEquals("type 目录下有 a.txt。", rebuiltFallback[2].content)

        // When template supports tool_calls natively, reconstruct assistantToolCalls + toolResult + assistant.
        val rebuiltNative = adapter.buildHistoryMessagesForAssistantTurn(
            dialect = com.example.engine.ModelToolDialect.HERMES_XML,
            chatTemplate = "{% if m.tool_calls %}<tool_call>{% endif %}",
            cleanedFinalText = "type 目录下有 a.txt。",
            toolTraceJson = encoded
        )
        assertEquals(3, rebuiltNative.size)
        assertEquals("assistant", rebuiltNative[0].role)
        assertEquals(1, rebuiltNative[0].toolCalls.size)
        assertEquals("tool", rebuiltNative[1].role)
        assertEquals("assistant", rebuiltNative[2].role)
    }

    @Test
    fun fallbackParserRecoversUnclosedToolCallAndTrailingCommas() {
        val adapter = com.example.engine.UnifiedToolCallAdapter
        val known = setOf("ws_write", "ws_list")
        val unclosed = adapter.extractFallbackToolCalls(
            "准备写入\n<tool_call>\n{\"name\":\"ws_write\",\"arguments\":{\"path\":\"type/a.txt\",\"content\":\"ok\",},}",
            known
        )
        assertEquals(1, unclosed.toolCalls.size)
        assertEquals("ws_write", unclosed.toolCalls[0].name)
        assertEquals("准备写入", unclosed.cleanedText)
    }
}
