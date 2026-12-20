package com.matheus.app.ai.workshop

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import kotlinx.coroutines.delay

private val S3Bg = Color(0xFF07120E)
private val S3Panel = Color(0xFF10201A)
private val S3Muted = Color(0xFF9DB4A8)
private val S3Silver = Color(0xFFF2EFE6)
private val S3Accent = Color(0xFF1DBE8B)
private val S3Gold = Color(0xFFC9A44C)
private val S3GoldSoft = Color(0xFF8A7134)
private val S3Amber = Color(0xFFE0A458)
private val S3Warn = Color(0xFFFFD08A)

/**
 * The only JS bridge surface: a node was tapped, the scene is ready,
 * or it failed. No system command can ever cross from the scene.
 */
private class Scene3DBridge(
    private val validNodeIds: Set<String>,
    private val onNodeSelected: (String) -> Unit,
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onNodeSelected(id: String?) {
        // Unknown ids from the page are ignored, never acted on.
        if (id != null && id in validNodeIds) {
            main.post { onNodeSelected(id) }
        }
    }

    @JavascriptInterface
    fun onReady() {
        main.post { onReady() }
    }

    @JavascriptInterface
    fun onError(code: String?) {
        val safe = (code ?: "unknown").take(80)
        main.post { onError(safe) }
    }
}

/**
 * Restricted scene WebView: file/content access off, no DOM storage,
 * no mixed content, every navigation blocked, and requests answered
 * only for the whitelisted local routes (page/script/scene JSON and
 * the bundled Three.js assets) under a virtual origin. Anything else
 * gets a 403 with an empty body — there is no network path out.
 */
@SuppressLint("SetJavaScriptEnabled")
fun createScene3DWebView(
    context: Context,
    scene: Scene3DData,
    onNodeSelected: (String) -> Unit,
    onReady: () -> Unit,
    onError: (String) -> Unit
): WebView {
    val sceneJson = scene.toJson().toString().toByteArray(Charsets.UTF_8)
    // Native watchdog: if the page itself never loads (old WebView,
    // blocked navigation, JS engine hang), neither the JS watchdog
    // nor onReady/onError can fire. Report a load timeout from
    // native code so the card always falls back to the node list
    // instead of spinning forever. Callbacks settle exactly once.
    // Batch 15: a late ready (slow Three.js parse on a low-end
    // phone) must win over an earlier timeout error, so ready and
    // error settle separately instead of exactly-once together.
    val readySettled = java.util.concurrent.atomic.AtomicBoolean(false)
    val errorSettled = java.util.concurrent.atomic.AtomicBoolean(false)
    val mainHandler = Handler(Looper.getMainLooper())
    lateinit var watchdog: Runnable
    fun settleReady() {
        if (readySettled.compareAndSet(false, true)) {
            mainHandler.removeCallbacks(watchdog)
            onReady()
        }
    }
    fun settleError(code: String) {
        if (!readySettled.get() &&
            errorSettled.compareAndSet(false, true)
        ) {
            onError(code)
        }
    }
    watchdog = Runnable { settleError("scene-load-timeout") }
    mainHandler.postDelayed(watchdog, 45_000)
    return WebView(context).apply {
        setBackgroundColor(0xFF07120E.toInt())
        settings.javaScriptEnabled = true // local page + Three.js only
        settings.domStorageEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = true
        settings.safeBrowsingEnabled = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        addJavascriptInterface(
            Scene3DBridge(
                scene.nodes.map { it.id }.toSet(),
                onNodeSelected, ::settleReady, ::settleError
            ),
            "MatheuxScene3D"
        )
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(
                msg: android.webkit.ConsoleMessage?
            ): Boolean {
                // Real diagnosis on the card instead of a bare
                // timeout — but a console error (e.g. Three.js
                // module parse failure on an old WebView) is exactly
                // what triggers the in-page 2.5D fallback scene, so
                // give it a grace period to become ready before
                // settling as an error. Ready cancels the watchdog
                // and settleError is suppressed once ready.
                if (msg?.messageLevel() ==
                    android.webkit.ConsoleMessage.MessageLevel.ERROR &&
                    !(msg.message() ?: "").contains("favicon")
                ) {
                    val code = "console-" +
                        (msg.message() ?: "error").take(60)
                    // Kick the in-page fallback now (module parse
                    // errors may not fire window.onerror).
                    mainHandler.post {
                        evaluateJavascript(
                            "window.__sceneFallback && " +
                                "window.__sceneFallback('console')",
                            null
                        )
                    }
                    mainHandler.postDelayed(
                        { settleError(code) }, 40_000
                    )
                }
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            // Only the scene page itself may load; every other
            // navigation is refused. Returning true for the page
            // URL too cancels the initial loadUrl on some WebView
            // versions, so neither ready nor the JS watchdog fires.
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean = request?.url?.toString() != Scene3DPage.PAGE_URL

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                url: String?
            ): Boolean = url != Scene3DPage.PAGE_URL

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse {
                val url = request?.url?.toString().orEmpty()
                val route = Scene3DPage.routeFor(url)
                    ?: return WebResourceResponse(
                        "text/plain", "utf-8", 403, "Forbidden",
                        emptyMap(), ByteArrayInputStream(ByteArray(0))
                    )
                val bytes = when (route) {
                    Scene3DPage.Route.PAGE ->
                        Scene3DPage.html.toByteArray(Charsets.UTF_8)
                    Scene3DPage.Route.BOOT ->
                        Scene3DPage.bootScript.toByteArray(Charsets.UTF_8)
                    Scene3DPage.Route.SCRIPT ->
                        Scene3DPage.script.toByteArray(Charsets.UTF_8)
                    Scene3DPage.Route.SCENE_JSON -> sceneJson
                    Scene3DPage.Route.SCENE_DATA ->
                        ("window.__sceneData=" +
                            scene.toJson().toString() + ";")
                            .toByteArray(Charsets.UTF_8)
                    Scene3DPage.Route.THREE_MODULE,
                    Scene3DPage.Route.THREE_CORE ->
                        runCatching {
                            context.assets.open(
                                Scene3DPage.assetPath(route)!!
                            ).use { it.readBytes() }
                        }.getOrElse {
                            return WebResourceResponse(
                                "text/plain", "utf-8", 500, "Asset missing",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                }
                return WebResourceResponse(
                    Scene3DPage.mimeType(route), "utf-8", 200, "OK",
                    mapOf("Cache-Control" to "no-store"),
                    ByteArrayInputStream(bytes)
                )
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = "load-${error?.errorCode ?: 0}"
                    mainHandler.post {
                        evaluateJavascript(
                            "window.__sceneFallback && " +
                                "window.__sceneFallback('load')",
                            null
                        )
                    }
                    mainHandler.postDelayed({ settleError(code) }, 40_000)
                }
            }
        }
        loadUrl(Scene3DPage.PAGE_URL)
    }
}

private fun destroyScene3DWebView(webView: WebView) {
    (webView.parent as? ViewGroup)?.removeView(webView)
    webView.stopLoading()
    webView.removeJavascriptInterface("MatheuxScene3D")
    webView.webChromeClient = null
    webView.destroy()
}

fun sceneNodeKindLabel(kind: SceneNodeKind): String = when (kind) {
    SceneNodeKind.TOPIC -> "موضوع"
    SceneNodeKind.AGENT -> "وكيل"
    SceneNodeKind.COMPUTER -> "كمبيوتر"
    SceneNodeKind.TASK -> "مهمة"
    SceneNodeKind.PLAN -> "خطة"
    SceneNodeKind.REPORT -> "تقرير"
    SceneNodeKind.FILE -> "ملف"
    SceneNodeKind.EVIDENCE -> "دليل"
    SceneNodeKind.TOOL -> "أداة"
}

/**
 * Expanded content of a SCENE_3D card (the card itself stays folded
 * in the bubble until آرام opens it). Expanding only changes this
 * card's height inside the same composition, so the composer draft
 * and reading position are untouched. When WebGL is unavailable or
 * loading fails, a useful node list replaces the canvas.
 */
/**
 * Batch 15: only ONE scene WebView/WebGL context lives at a time.
 * Every expanded scene card used to create its own WebView; on a
 * low-end phone several live WebGL contexts starve the GPU process
 * and every scene hangs on «جارٍ تحميل المشهد». Other cards show
 * the node list with a button to claim the live scene here.
 */
object Scene3DActive {
    var current by mutableStateOf<String?>(null)
}

@Composable
fun Scene3DCardContent(
    card: RichCard,
    availability: List<AgentAvailability>,
    messages: List<WorkshopMessage>,
    authorId: String,
    onCardAction: (String, RichCard?) -> Unit,
    onOpenComputer: (String) -> Unit
) {
    val scene = remember(card, availability, messages, authorId) {
        Scene3DBuilder.resolve(card, availability, messages, authorId)
    }
    val fingerprint = remember(scene) { scene.fingerprint() }
    val context = LocalContext.current

    val selectedState = remember { mutableStateOf<String?>(null) }
    val readyState = remember { mutableStateOf(false) }
    val errorState = remember { mutableStateOf<String?>(null) }
    var showList by remember { mutableStateOf(false) }
    var tall by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    val isActiveScene = Scene3DActive.current == fingerprint
    LaunchedEffect(fingerprint) {
        if (Scene3DActive.current == null) {
            Scene3DActive.current = fingerprint
        }
    }
    DisposableEffect(fingerprint) {
        onDispose {
            if (Scene3DActive.current == fingerprint) {
                Scene3DActive.current = null
            }
        }
    }
    val selectedId = selectedState.value
    val ready = readyState.value
    val error = errorState.value

    LaunchedEffect(fingerprint) {
        selectedState.value = scene.focusNodeId ?: scene.nodes.firstOrNull()?.id
        readyState.value = false
        errorState.value = null
        delay(45_000)
        if (!readyState.value && errorState.value == null) {
            errorState.value = "timeout"
        }
    }

    // One WebView per scene fingerprint: no reload on recomposition,
    // destroyed (with its JS bridge) when the card leaves composition
    // or the scene really changes.
    // Created only while this card owns the single live scene;
    // a fresh attempt (retry) builds a brand-new WebView instead
    // of reloading a settled/dead one.
    val webView = remember(fingerprint, attempt, isActiveScene) {
        if (!isActiveScene) null else createScene3DWebView(
            context, scene,
            onNodeSelected = { selectedState.value = it },
            onReady = {
                readyState.value = true
                errorState.value = null
            },
            onError = {
                if (!readyState.value) errorState.value = it
            }
        )
    }
    DisposableEffect(webView) {
        onDispose { webView?.let { destroyScene3DWebView(it) } }
    }

    fun selectNode(id: String) {
        selectedState.value = id
        if (ready && error == null) {
            // id is validated against the scene, so this is safe.
            webView?.evaluateJavascript(
                "window.__sceneSelect('$id')", null
            )
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "${scene.nodes.size} عقدة • ${scene.links.size} رابط",
                color = S3Muted, fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { showList = !showList }) {
                Text(
                    if (showList) "عرض ثلاثي الأبعاد" else "قائمة العقد",
                    color = S3Gold, fontSize = 11.5.sp
                )
            }
            TextButton(onClick = { tall = !tall }) {
                Text(
                    if (tall) "تصغير" else "توسيع",
                    color = S3Gold, fontSize = 11.5.sp
                )
            }
        }
        if (!isActiveScene) {
            Text(
                "المشهد الحي يعمل في بطاقة أخرى الآن حتى لا تتزاحم " +
                    "سياقات WebGL على الجهاز؛ هذه قائمة العقد نفسها.",
                color = S3Muted, fontSize = 11.5.sp, lineHeight = 16.sp
            )
            TextButton(onClick = {
                Scene3DActive.current = fingerprint
                errorState.value = null
                readyState.value = false
                attempt++
            }) {
                Text("عرض المشهد ثلاثي الأبعاد هنا", color = S3Gold, fontSize = 12.sp)
            }
            Scene3DNodeList(scene, selectedId, ::selectNode)
        } else if (error != null || showList) {
            if (error != null) {
                Text(
                    if (error == "webgl-unavailable") {
                        "WebGL غير متاح على هذا الجهاز؛ هذه قائمة العقد نفسها."
                    } else {
                        "تعذّر تحميل المشهد ثلاثي الأبعاد ($error)؛ هذه قائمة العقد نفسها."
                    },
                    color = S3Warn, fontSize = 11.5.sp, lineHeight = 16.sp
                )
                TextButton(onClick = {
                    errorState.value = null
                    readyState.value = false
                    attempt++
                }) {
                    Text("إعادة محاولة تحميل المشهد", color = S3Gold, fontSize = 12.sp)
                }
                Spacer(Modifier.height(5.dp))
                // Keep the WebView mounted while the error shows:
                // a slow scene may still become ready and replace
                // this message (batch 15 root cause).
                if (webView != null) {
                    Box(
                        Modifier.fillMaxWidth().height(300.dp)
                            .background(S3Bg, RoundedCornerShape(12.dp))
                            .border(1.dp, S3GoldSoft, RoundedCornerShape(12.dp))
                    ) {
                        AndroidView(
                            factory = { webView },
                            modifier = Modifier.fillMaxWidth().height(300.dp)
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                }
            }
            Scene3DNodeList(scene, selectedId, ::selectNode)
        } else {
            Box(
                Modifier.fillMaxWidth()
                    .height(if (tall) 520.dp else 300.dp)
                    .background(S3Bg, RoundedCornerShape(12.dp))
                    .border(1.dp, S3GoldSoft, RoundedCornerShape(12.dp))
            ) {
                AndroidView(
                    factory = { webView!! },
                    modifier = Modifier.fillMaxWidth()
                        .height(if (tall) 520.dp else 300.dp)
                )
                if (!ready) {
                    Text(
                        "جارٍ تحميل المشهد…",
                        color = S3Muted, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                Row(
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Scene3DZoomButton("+") {
                        webView?.evaluateJavascript(
                            "window.__sceneZoom && window.__sceneZoom(0.78)", null
                        )
                    }
                    Scene3DZoomButton("−") {
                        webView?.evaluateJavascript(
                            "window.__sceneZoom && window.__sceneZoom(1.28)", null
                        )
                    }
                    Scene3DZoomButton("⟲") {
                        webView?.evaluateJavascript(
                            "window.__sceneReset && window.__sceneReset()", null
                        )
                    }
                }
            }
            Text(
                "حلقة ذهبية = متحقق من حالة التطبيق • حلقة كهرمانية = مقدم من وكيل",
                color = S3Muted, fontSize = 10.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        scene.node(selectedId)?.let { node ->
            Spacer(Modifier.height(7.dp))
            Scene3DNodeDetail(
                node = node,
                availability = availability,
                onOpenComputer = onOpenComputer,
                onRequestReport = {
                    onCardAction(
                        "اعرضوا «${node.label}» كاملاً في المحادثة مع أدلته",
                        card
                    )
                }
            )
        }
    }
}

@Composable
private fun Scene3DZoomButton(label: String, onClick: () -> Unit) {
    Surface(
        color = S3Panel, shape = CircleShape,
        modifier = Modifier.border(1.dp, S3GoldSoft, CircleShape)
            .clickable { onClick() }
    ) {
        Text(
            label, color = S3Gold, fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
        )
    }
}

/** Useful fallback / accessibility list of the exact same nodes. */
@Composable
private fun Scene3DNodeList(
    scene: Scene3DData,
    selectedId: String?,
    onSelect: (String) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        scene.nodes.forEach { node ->
            val verified = node.provenance == SceneProvenance.VERIFIED
            Surface(
                color = S3Panel, shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(
                        1.dp,
                        if (node.id == selectedId) S3Gold
                        else if (verified) S3GoldSoft else S3Amber,
                        RoundedCornerShape(10.dp)
                    )
                    .clickable { onSelect(node.id) }
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.width(9.dp).height(9.dp).background(
                            if (verified) S3Accent else S3Amber, CircleShape
                        )
                    )
                    Spacer(Modifier.width(7.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            node.label, color = S3Silver, fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            sceneNodeKindLabel(node.kind) +
                                if (node.status.isNotBlank()) {
                                    " • ${node.status}"
                                } else "",
                            color = S3Muted, fontSize = 10.5.sp
                        )
                    }
                    Text(
                        if (verified) "متحقق" else "من وكيل",
                        color = if (verified) S3Accent else S3Amber,
                        fontSize = 10.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun Scene3DNodeDetail(
    node: SceneNode,
    availability: List<AgentAvailability>,
    onOpenComputer: (String) -> Unit,
    onRequestReport: () -> Unit
) {
    val verified = node.provenance == SceneProvenance.VERIFIED
    Surface(
        color = S3Panel, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
            .border(
                1.dp, if (verified) S3Gold else S3Amber,
                RoundedCornerShape(12.dp)
            )
    ) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    node.label, color = S3Silver, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    if (verified) "✓ متحقق من حالة التطبيق"
                    else "مقدم من وكيل — غير متحقق",
                    color = if (verified) S3Accent else S3Amber,
                    fontSize = 10.sp, fontWeight = FontWeight.Bold
                )
            }
            Text(
                sceneNodeKindLabel(node.kind) +
                    if (node.status.isNotBlank()) " • ${node.status}" else "" +
                    (node.progressPercent?.let { " • $it%" } ?: ""),
                color = S3Muted, fontSize = 11.sp
            )
            if (node.detail.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    node.detail, color = S3Silver, fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
            // Real connection state, even for agent-provided nodes.
            node.agentId?.let { agentId ->
                availability.firstOrNull { it.agent.id == agentId }?.let { avail ->
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "حالة الاتصال المتحققة: ${avail.statusAr}",
                        color = S3Accent, fontSize = 11.sp, lineHeight = 15.sp
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                node.agentId?.let { agentId ->
                    TextButton(onClick = { onOpenComputer(agentId) }) {
                        Text(
                            "فتح كمبيوتر الوكيل الحي",
                            color = S3Gold, fontSize = 12.sp
                        )
                    }
                }
                if (node.kind in setOf(
                        SceneNodeKind.REPORT, SceneNodeKind.PLAN,
                        SceneNodeKind.FILE, SceneNodeKind.EVIDENCE
                    )
                ) {
                    TextButton(onClick = onRequestReport) {
                        Text(
                            "طلب عرضه كاملاً في المحادثة",
                            color = S3Gold, fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}
