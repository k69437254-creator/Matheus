package com.matheus.app

import com.matheus.app.ai.AiChatMessage
import com.matheus.app.ai.AiHttpResponse
import com.matheus.app.ai.AiHttpTransport
import com.matheus.app.ai.AiProvider
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeySource
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.catalog.AppCatalog
import com.matheus.app.ai.internet.BarrierDetector
import com.matheus.app.ai.internet.BarrierKind
import com.matheus.app.ai.internet.HeaderAnalyzer
import com.matheus.app.ai.internet.HostSafety
import com.matheus.app.ai.internet.HtmlExtractor
import com.matheus.app.ai.internet.InternetAgentLoop
import com.matheus.app.ai.internet.InternetCommandParser
import com.matheus.app.ai.internet.InternetFetchResult
import com.matheus.app.ai.internet.InternetFetcher
import com.matheus.app.ai.internet.InternetIntent
import com.matheus.app.ai.internet.InternetLimits
import com.matheus.app.ai.internet.InternetScope
import com.matheus.app.ai.internet.InternetToolCallParser
import com.matheus.app.ai.internet.InternetTools
import com.matheus.app.ai.internet.OpenApiExtractor
import com.matheus.app.ai.internet.WebSearch
import com.matheus.app.ai.workshop.DirectiveParser
import com.matheus.app.ai.workshop.ExecutionPlanner
import com.matheus.app.ai.workshop.MentionParser
import com.matheus.app.ai.workshop.WorkshopAgents
import com.matheus.app.ai.workshop.WorkshopCodec
import com.matheus.app.ai.workshop.WorkshopEngine
import com.matheus.app.ai.workshop.WorkshopLimits
import com.matheus.app.ai.workshop.WorkshopMessage
import com.matheus.app.ai.workshop.WorkshopPlanExecutor
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class InternetWorkshopCatalogTest {

    // ---------- Internet routing ----------
    @Test fun internetCommandRouting() {
        assertEquals(InternetIntent.Search("أخبار أندرويد"),
            InternetCommandParser.parse("ابحث في الإنترنت عن أخبار أندرويد"))
        assertEquals(InternetIntent.Search("kotlin coroutines"),
            InternetCommandParser.parse("search the web for kotlin coroutines"))
        assertEquals(InternetIntent.Open("https://example.com/page"),
            InternetCommandParser.parse("افتح https://example.com/page"))
        assertEquals(InternetIntent.Download("https://example.com/a.zip"),
            InternetCommandParser.parse("نزّل https://example.com/a.zip"))
        assertEquals(InternetIntent.Inspect("https://example.com"),
            InternetCommandParser.parse("افحص https://example.com"))
        assertEquals(InternetIntent.ExtractApis("https://example.com"),
            InternetCommandParser.parse("استخرج api من https://example.com"))
        assertTrue(InternetCommandParser.parse("ما آخر أخبار التقنية في الإنترنت؟")
            is InternetIntent.Task)
        assertNull(InternetCommandParser.parse("اشرح لي دوال التطبيق"))
    }

    @Test fun toolCallParsing() {
        val call = InternetToolCallParser.parse(
            "سأبحث الآن\n```tool\n{\"tool\":\"web_search\",\"args\":{\"query\":\"frida gadget\"}}\n```")
        assertEquals("web_search", call?.tool)
        assertEquals("frida gadget", call?.args?.get("query"))
        assertNull(InternetToolCallParser.parse("إجابة نهائية بلا أداة"))
        assertNull(InternetToolCallParser.parse("```tool\n{\"tool\":\"rm_rf\",\"args\":{}}\n```"))
    }

    // ---------- HTML / API extraction ----------
    private val sampleHtml = """
        <html><head><title>Example &amp; Co</title>
        <meta name="description" content="وصف الصفحة">
        <script src="/static/app.js"></script></head>
        <body><h1>مرحباً</h1><p>نص ظاهر</p>
        <a href="/about">من نحن</a>
        <a href="https://other.example/x">خارجي</a>
        <form action="/login" method="post">
          <input name="username" type="text"><input name="password" type="password">
        </form>
        <script>fetch("/api/v1/users"); const ws = new WebSocket("wss://example.com/socket");</script>
        </body></html>
    """.trimIndent()

    @Test fun htmlExtractionFindsTextLinksFormsAndApis() {
        val page = HtmlExtractor.extract(sampleHtml, "https://example.com/")
        assertEquals("Example & Co", page.title)
        assertEquals("وصف الصفحة", page.metaDescription)
        assertTrue(page.text.contains("نص ظاهر"))
        assertFalse(page.text.contains("fetch("))
        assertTrue(page.links.any { it.url == "https://example.com/about" && it.sameHost })
        assertTrue(page.links.any { it.url == "https://other.example/x" && !it.sameHost })
        assertEquals(listOf("https://example.com/static/app.js"), page.scripts)
        assertTrue(page.apiCandidates.any { it.contains("/api/v1/users") })
        assertTrue(page.apiCandidates.any { it.startsWith("wss://") })
        val form = page.forms.single()
        assertEquals("POST", form.method)
        assertTrue(form.fields.contains("password:password"))
    }

    @Test fun openApiExtraction() {
        val doc = """{"openapi":"3.0.0","info":{"title":"Pet API","version":"1.2"},
            "servers":[{"url":"https://api.example.com"}],
            "paths":{"/pets":{"get":{"summary":"List pets"},"post":{"operationId":"createPet"}},
                     "/pets/{id}":{"delete":{}}}}"""
        val info = OpenApiExtractor.parse(doc)!!
        assertEquals("Pet API", info.title)
        assertEquals(listOf("https://api.example.com"), info.servers)
        assertEquals(3, info.operations.size)
        assertTrue(info.operations.any { it.method == "GET" && it.path == "/pets" })
        assertNull(OpenApiExtractor.parse("<html>not api</html>"))
        val yaml = OpenApiExtractor.parseYamlPaths(
            "openapi: 3.0.0\ninfo:\n  title: Yaml API\npaths:\n  /items:\n    get:\n      summary: x\n")
        assertEquals(1, yaml?.operations?.size)
    }

    @Test fun searchResultParsing() {
        val ddg = """<a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fdoc">Doc Title</a>
            <a class="result__snippet">A snippet</a>"""
        val results = WebSearch.parseDuckDuckGo(ddg)
        assertEquals(1, results.size)
        assertEquals("https://example.com/doc", results[0].url)
        assertEquals("Doc Title", results[0].title)
        val bing = """<li class="b_algo"><h2><a href="https://example.org/a">Bing Title</a></h2><p>bing snippet</p></li>"""
        assertEquals("https://example.org/a", WebSearch.parseBing(bing).single().url)
    }

    @Test fun barriersAndHostSafety() {
        assertEquals(BarrierKind.CAPTCHA,
            BarrierDetector.detect(200, "<div class=\"g-recaptcha\"></div>"))
        assertEquals(BarrierKind.LOGIN_WALL, BarrierDetector.detect(401, ""))
        assertEquals(BarrierKind.FORBIDDEN, BarrierDetector.detect(403, "nope"))
        assertNull(BarrierDetector.detect(200, sampleHtml))
        assertTrue(HostSafety.isPrivateLiteral("127.0.0.1"))
        assertTrue(HostSafety.isPrivateLiteral("192.168.1.5"))
        assertTrue(HostSafety.isPrivateLiteral("localhost"))
        assertFalse(HostSafety.isPrivateLiteral("example.com"))
        assertThrows(IllegalArgumentException::class.java) {
            HostSafety.requireFetchable("http://127.0.0.1/admin", InternetScope())
        }
        // Explicitly authorized private host is allowed.
        HostSafety.requireFetchable("http://127.0.0.1/admin", InternetScope.confirmed("127.0.0.1"))
    }

    @Test fun headerAnalysisCookiesAndCors() {
        val analysis = HeaderAnalyzer.analyze(mapOf(
            "Content-Type" to listOf("text/html"),
            "Access-Control-Allow-Origin" to listOf("*"),
            "Set-Cookie" to listOf("session=abc; Path=/; HttpOnly"),
            "X-Content-Type-Options" to listOf("nosniff")
        ))
        assertEquals("nosniff", analysis.securityHeaders["X-Content-Type-Options"])
        assertNull(analysis.securityHeaders["Content-Security-Policy"])
        assertEquals("*", analysis.corsAllowOrigin)
        val cookie = analysis.cookies.single()
        assertEquals("session", cookie.name)
        assertTrue(cookie.httpOnly); assertFalse(cookie.secure)
        assertTrue(analysis.findings.any { it.contains("CORS") })
        assertTrue(analysis.findings.any { it.contains("Secure") })
    }

    // ---------- Tool loop with a fake fetcher ----------
    private fun fakeFetcher(pages: Map<String, String>): InternetFetcher =
        InternetFetcher { url, _, _, _, _, _ ->
            val body = pages[url] ?: pages.entries.firstOrNull { url.startsWith(it.key) }?.value
                ?: error("no fake page for $url")
            InternetFetchResult(200, url, mapOf("Content-Type" to listOf("text/html")),
                body.toByteArray(Charsets.UTF_8), false, emptyList(), null, 1)
        }

    @Test fun agentLoopSearchesOpensAndAnswersWithSources() {
        val dir = Files.createTempDirectory("matheus-dl").toFile()
        val tools = InternetTools(
            fakeFetcher(mapOf(
                "https://html.duckduckgo.com" to
                    """<a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fdoc">Doc</a><a class="result__snippet">s</a>""",
                "https://example.com/doc" to sampleHtml
            )), dir, InternetLimits(maxSteps = 4))
        var turn = 0
        val loop = InternetAgentLoop(tools, InternetLimits(maxSteps = 4)) { _, _ ->
            turn++
            Result.success(when (turn) {
                1 -> "```tool\n{\"tool\":\"web_search\",\"args\":{\"query\":\"example doc\"}}\n```"
                2 -> "```tool\n{\"tool\":\"open_url\",\"args\":{\"url\":\"https://example.com/doc\"}}\n```"
                else -> "وجدت الصفحة وفيها نص ظاهر."
            })
        }
        val result = loop.run("ابحث عن example doc وافتح أول نتيجة")
        assertEquals(2, result.steps.size)
        assertTrue(result.steps.all { it.ok })
        assertTrue(result.sources.contains("https://example.com/doc"))
        assertTrue(result.answer.contains("نص ظاهر"))
        assertFalse(result.exhaustedSteps)
    }

    @Test fun agentLoopRespectsStepLimit() {
        val dir = Files.createTempDirectory("matheus-dl2").toFile()
        val tools = InternetTools(
            fakeFetcher(mapOf("https://example.com/" to sampleHtml)), dir,
            InternetLimits(maxSteps = 2))
        val loop = InternetAgentLoop(tools, InternetLimits(maxSteps = 2)) { _, user ->
            if (user.contains("انتهت خطوات الأدوات")) Result.success("خلاصة جزئية")
            else Result.success("```tool\n{\"tool\":\"open_url\",\"args\":{\"url\":\"https://example.com/\"}}\n```")
        }
        val result = loop.run("افتح الموقع مراراً")
        assertEquals(2, result.steps.size)
        assertTrue(result.exhaustedSteps)
        assertEquals("خلاصة جزئية", result.answer)
    }

    @Test fun activeProbeAndNonGetRequireAuthorizedScope() {
        val dir = Files.createTempDirectory("matheus-dl3").toFile()
        val tools = InternetTools(fakeFetcher(mapOf("https://example.com" to sampleHtml)), dir)
        val probe = tools.execute(com.matheus.app.ai.internet.InternetToolCall(
            "active_probe", mapOf("url" to "https://example.com")))
        assertFalse(probe.ok)
        assertTrue(probe.text.contains("مصرّح"))
        val post = tools.execute(com.matheus.app.ai.internet.InternetToolCall(
            "http_request", mapOf("url" to "https://example.com/api", "method" to "POST")))
        assertFalse(post.ok)
    }

    @Test fun downloadSavesFileWithHashAndNeverOverwrites() {
        val dir = Files.createTempDirectory("matheus-dl4").toFile()
        val tools = InternetTools(
            fakeFetcher(mapOf("https://example.com/report.txt" to "hello matheus")), dir)
        val first = tools.execute(com.matheus.app.ai.internet.InternetToolCall(
            "download_file", mapOf("url" to "https://example.com/report.txt")))
        assertTrue(first.ok)
        assertTrue(File(dir, "report.txt").readText() == "hello matheus")
        assertTrue(first.text.contains("SHA-256="))
        tools.execute(com.matheus.app.ai.internet.InternetToolCall(
            "download_file", mapOf("url" to "https://example.com/report.txt")))
        assertTrue(File(dir, "report-1.txt").exists())
    }

    // ---------- Workshop ----------
    @Test fun mentionParsingAndAutocomplete() {
        assertEquals(listOf("claude", "groq"),
            MentionParser.handlesIn("@claude راجع الكود و @groq لخّص"))
        assertEquals(listOf("anthropic", "groq"),
            MentionParser.agentsIn("@claude و @groq").map { it.id })
        assertEquals("cl", MentionParser.partialAt("مرحباً @cl"))
        assertNull(MentionParser.partialAt("بريد user@example.com"))
        assertEquals(listOf("claude"),
            MentionParser.suggestions("cl").map { it.handle })
        assertEquals(WorkshopAgents.all.size, MentionParser.suggestions("").size)
        val claude = WorkshopAgents.byHandle("claude")!!
        val (completed, cursor) = MentionParser.complete("اسأل @cl", 8, claude)
        assertEquals("اسأل @claude ", completed)
        assertEquals(completed.length, cursor)
    }

    @Test fun directiveParsingValidatesReplyReactionAndTags() {
        val known = setOf("m1", "m2")
        val parsed = DirectiveParser.parse(
            "أوافق جزئياً.\n```workshop\n{\"react\":{\"messageId\":\"m1\",\"emoji\":\"👍\"}," +
                "\"tag\":[\"groq\",\"claude\",\"nobody\"],\"replyTo\":\"m2\",\"done\":true}\n```",
            selfId = "anthropic", knownMessageIds = known)
        assertEquals("أوافق جزئياً.", parsed.cleanText)
        assertEquals("m1", parsed.reactToMessageId)
        assertEquals("👍", parsed.reactionEmoji)
        assertEquals(listOf("groq"), parsed.tagHandles) // self + unknown dropped
        assertEquals("m2", parsed.replyToId)
        assertTrue(parsed.agreesDone)
        val invalid = DirectiveParser.parse(
            "نص\n```workshop\n{\"react\":{\"messageId\":\"ghost\",\"emoji\":\"💣\"}}\n```",
            selfId = "groq", knownMessageIds = known)
        assertNull(invalid.reactToMessageId)
        assertNull(invalid.reactionEmoji)
    }

    @Test fun workshopRoundsTagsReactionsAndLimits() {
        val claude = WorkshopAgents.byHandle("claude")!!
        val groq = WorkshopAgents.byHandle("groq")!!
        val calls = mutableListOf<String>()
        val engine = WorkshopEngine(
            runner = { agent, _, prompt ->
                calls += agent.id
                // Claude reacts to the user message and tags Groq in round 1.
                val userId = Regex("""\[([0-9a-f-]{36})\] آرام""").find(prompt)?.groupValues?.get(1)
                if (agent.id == "anthropic" && userId != null) {
                    Result.success("تحليلي الأول.\n```workshop\n{\"react\":{\"messageId\":\"$userId\",\"emoji\":\"💡\"},\"tag\":[\"groq\"]}\n```")
                } else {
                    Result.success("مساهمة ${agent.handle}")
                }
            },
            limits = WorkshopLimits(maxRounds = 2, maxMessages = 10)
        )
        val result = engine.discuss("@claude ما رأيك؟", listOf(claude, groq))
        // Tagged agent speaks first, then the tagged-by-agent joins.
        assertEquals("anthropic", calls.first())
        assertTrue(calls.contains("groq"))
        assertEquals(2, result.roundsUsed)
        val userMessage = result.messages.first { it.isUser }
        assertEquals(listOf("anthropic"), userMessage.mentions)
        assertTrue(userMessage.reactions.any { it.agentId == "anthropic" && it.emoji == "💡" })
        assertTrue(result.stoppedReason.contains("الجولات"))
    }

    @Test fun workshopMissingKeyIsSystemNoteNotFakeReply() {
        val claude = WorkshopAgents.byHandle("claude")!!
        val engine = WorkshopEngine(
            runner = { agent, _, _ ->
                Result.failure(IllegalStateException(
                    com.matheus.app.ai.missingKeyMessage(agent.provider)))
            },
            limits = WorkshopLimits(maxRounds = 3)
        )
        val result = engine.discuss("ناقش", listOf(claude))
        assertEquals(listOf("anthropic"), result.unavailable)
        assertTrue(result.messages.none { it.authorId == "anthropic" })
        assertTrue(result.messages.any { it.authorId == "system" && it.text.contains("لا يوجد مفتاح") })
    }

    @Test fun workshopCodecRoundTrip() {
        val messages = listOf(
            WorkshopMessage(id = "m1", authorId = "user", text = "@claude مرحباً",
                mentions = listOf("anthropic")),
            WorkshopMessage(id = "m2", authorId = "anthropic", text = "أهلاً",
                replyToId = "m1",
                reactions = listOf(com.matheus.app.ai.workshop.WorkshopReaction("groq", "👍")),
                round = 1)
        )
        val decoded = WorkshopCodec.decode(WorkshopCodec.encode(messages))
        assertEquals(messages, decoded)
    }

    @Test fun executionPlanMapsToRealCommandsAndReports() {
        val plan = ExecutionPlanner.fromLines("خطة", listOf(
            "1. افحص التطبيق",
            "- ابحث في الإنترنت عن frida gadget",
            "2. شيء لا أداة له إطلاقاً هنا"
        ))
        assertEquals(3, plan.steps.size)
        assertNotNull(plan.steps[0].command)
        assertTrue(plan.steps[1].internetIntent is InternetIntent.Search)
        assertFalse(plan.steps[2].executable)
        val report = WorkshopPlanExecutor(
            executeCommand = { Result.success("ملخص حقيقي") },
            executeInternet = { Result.success("نتائج حقيقية") }
        ).execute(plan, conversationId = "c1")
        assertEquals(2, report.succeeded)
        assertTrue(report.task.pinned)
        assertEquals("partial", report.task.status)
        assertTrue(report.render().contains("ملخص حقيقي"))
    }

    // ---------- Catalog ----------
    @Test fun catalogSearchFindsScreensToolsAndRoutes() {
        assertEquals("screen.webapi", AppCatalog.search("فحص موقع api").first().id)
        assertTrue(AppCatalog.search("مفتاح مزود").any { it.id == "route.provider.key" })
        assertTrue(AppCatalog.search("ورشة الوكلاء").any { it.id == "section.workshop" })
        assertTrue(AppCatalog.search("تنزيل ملف من الإنترنت").any { it.id == "tool.internet" })
        assertTrue(AppCatalog.whereIs("أين أحفظ مفتاح Gemini")!!.contains("الإعدادات"))
        assertTrue(AppCatalog.contextForAgent("frida").contains("Frida"))
        assertTrue(AppCatalog.search("zzzzqqqq").isEmpty())
    }

    // ---------- Providers ----------
    @Test fun missingKeyFailsCleanlyForEveryProvider() {
        val client = AiProviderClient(ApiKeySource { _, _ -> null },
            AiHttpTransport { _, _, _, _ -> error("must not call network") })
        AiProvider.values().forEach { provider ->
            val config = ProviderConfig(provider, provider.defaultModel)
            assertFalse(client.hasKey(config))
            val result = client.complete(config, "sys", "hi")
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains(provider.title))
            assertFalse(client.test(config).ok)
        }
    }

    @Test fun anthropicNativeRequestAndParsing() {
        var seenUrl = ""; var seenHeaders: Map<String, String> = emptyMap(); var seenBody = ""
        val transport = AiHttpTransport { _, url, headers, body ->
            seenUrl = url; seenHeaders = headers; seenBody = body.orEmpty()
            AiHttpResponse(200, """{"content":[{"type":"text","text":"مرحباً من كلود"}],"stop_reason":"end_turn"}""")
        }
        val client = AiProviderClient(ApiKeySource { _, _ -> "sk-ant-test" }, transport)
        val reply = client.completeChat(
            ProviderConfig(AiProvider.ANTHROPIC, "claude-sonnet-4-5"), "نظام",
            listOf(AiChatMessage("user", "سلام"))).getOrThrow()
        assertEquals("مرحباً من كلود", reply)
        assertEquals("https://api.anthropic.com/v1/messages", seenUrl)
        assertEquals("sk-ant-test", seenHeaders["x-api-key"])
        assertEquals("2023-06-01", seenHeaders["anthropic-version"])
        val json = JSONObject(seenBody)
        assertEquals("نظام", json.getString("system"))
        assertEquals("user", json.getJSONArray("messages").getJSONObject(0).getString("role"))
    }

    @Test fun openAiCompatibleProvidersShareProtocol() {
        listOf(AiProvider.OPENAI, AiProvider.DEEPSEEK, AiProvider.XAI,
            AiProvider.MISTRAL, AiProvider.TOGETHER, AiProvider.GROQ).forEach { provider ->
            var seenUrl = ""; var seenHeaders: Map<String, String> = emptyMap()
            val transport = AiHttpTransport { _, url, headers, _ ->
                seenUrl = url; seenHeaders = headers
                AiHttpResponse(200, """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""")
            }
            val client = AiProviderClient(ApiKeySource { _, _ -> "key-123456" }, transport)
            assertEquals("ok", client.complete(
                ProviderConfig(provider, provider.defaultModel), "s", "u").getOrThrow())
            assertEquals("${provider.baseUrl}/chat/completions", seenUrl)
            assertEquals("Bearer key-123456", seenHeaders["Authorization"])
        }
    }

    @Test fun everyProviderHasWorkshopAgentAndFallbacks() {
        AiProvider.values().forEach { provider ->
            assertNotNull("no agent for $provider", WorkshopAgents.byProvider(provider))
            assertTrue(provider.defaultModel.isNotBlank())
        }
        assertEquals(AiProvider.values().size, WorkshopAgents.all.size)
        assertEquals(WorkshopAgents.all.size,
            WorkshopAgents.all.map { it.handle }.distinct().size)
        // Gemini keeps the raven; everyone else has a distinct generated emblem.
        val gemini = WorkshopAgents.byProvider(AiProvider.GEMINI)!!
        assertEquals(com.matheus.app.ai.workshop.AvatarKind.RAVEN_IMAGE, gemini.avatar.kind)
        assertTrue(WorkshopAgents.all.filter { it.id != "gemini" }
            .all { it.avatar.kind == com.matheus.app.ai.workshop.AvatarKind.GENERATED_EMBLEM })
    }
}
