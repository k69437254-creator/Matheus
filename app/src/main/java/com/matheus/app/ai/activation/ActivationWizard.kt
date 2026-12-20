package com.matheus.app.ai.activation

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.matheus.app.ai.AiProviderClient
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderConfig
import com.matheus.app.ai.ProviderReadinessStore
import com.matheus.app.ai.workshop.AgentAvailability
import com.matheus.app.ai.workshop.workshopAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// لوحة داكنة ذهبية متناسقة مع بقية Matheus (نفس قيم شاشة المحادثة).
private val WizardBg = Color(0xFF07120E)
private val WizardPanel = Color(0xFF10201A)
private val WizardPanelSoft = Color(0xFF0E1B16)
private val WizardGold = Color(0xFFC9A44C)
private val WizardGoldSoft = Color(0xFF8A7134)
private val WizardSilver = Color(0xFFF2EFE6)
private val WizardMuted = Color(0xFF9DB4A8)
private val WizardGreen = Color(0xFF1DBE8B)
private val WizardRed = Color(0xFFE57373)

/**
 * معالج تفعيل الوكلاء المعطّلين بمفاتيح رسمية.
 *
 * آرام وحده يسجل الدخول في الصفحة الرسمية داخل WebView داخلي (كوكيز جلسته
 * هو)، وينشئ المفتاح وينسخه ويلصقه بنفسه في الحقل الآمن. لا جلب تلقائي
 * للمفتاح، لا حسابات وهمية، لا تجاوز CAPTCHA/تحقق، ولا حفظ لكلمات السر.
 * الحفظ عبر [ApiKeyVault.put] بنفس keyId الإعدادات، ثم اختبار اتصال حقيقي
 * [AiProviderClient.test] وتسجيل النتيجة في [ProviderReadinessStore]؛ عند
 * الفشل يبقى المفتاح محفوظاً ولا يُحذف تلقائياً.
 */
@Composable
fun FreeKeyActivationWizard(
    modifier: Modifier = Modifier,
    onActivated: (agentId: String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vault = remember(context) { ApiKeyVault(context.applicationContext) }
    val settings = remember(context) { MatheuxSettingsStore(context.applicationContext) }

    var availability by remember { mutableStateOf<List<AgentAvailability>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var selectedAgentId by remember { mutableStateOf<String?>(null) }
    var webUrl by remember { mutableStateOf<String?>(null) }
    var keyInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var resultOk by remember { mutableStateOf<Boolean?>(null) }
    var resultMessage by remember { mutableStateOf<String?>(null) }

    suspend fun refreshAvailability() {
        val fresh = withContext(Dispatchers.IO) {
            workshopAvailability(context.applicationContext, vault, settings)
        }
        availability = fresh
        loaded = true
        val disabled = FreeKeyCatalog.rankedDisabledAgents(fresh)
        if (disabled.none { it.agent.id == selectedAgentId }) {
            selectedAgentId = disabled.firstOrNull()?.agent?.id
        }
    }

    LaunchedEffect(Unit) {
        runCatching { refreshAvailability() }.onFailure { error ->
            loaded = true
            resultOk = false
            resultMessage = "تعذّر قراءة حالة الوكلاء: ${error.message ?: error.javaClass.simpleName}. " +
                "أغلق المعالج وأعد فتحه؛ لم يتأثر أي مفتاح محفوظ."
        }
    }

    val disabled = FreeKeyCatalog.rankedDisabledAgents(availability)
    val selected = disabled.firstOrNull { it.agent.id == selectedAgentId }
        ?: disabled.firstOrNull()
    val offer = selected?.let { FreeKeyCatalog.suggestionFor(it) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(modifier.background(WizardBg)) {
            val openUrl = webUrl
            if (openUrl != null && offer != null) {
                OfficialPageWebView(
                    startUrl = openUrl,
                    stepsAr = offer.stepsAr,
                    onClose = { webUrl = null },
                    modifier = Modifier.fillMaxWidth().height(560.dp)
                )
            } else {
                // NOTE: no verticalScroll/fillMaxSize here — this wizard is
                // composed inside a LazyColumn item on the providers page;
                // a scrollable child measured with infinite height crashes
                // Compose. The parent list scrolls; we just lay out.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "تفعيل الوكلاء المعطّلين",
                        color = WizardGold, fontSize = 22.sp, fontWeight = FontWeight.Bold
                    )
                    Text(
                        "تنبيه: تسجيل الدخول وإنشاء المفتاح ونسخه بيدك وحدك يا آرام. " +
                            "التطبيق لا يجلب المفتاح تلقائياً ولا ينشئ حسابات ولا يتجاوز أي تحقق؛ " +
                            "هو يفتح الصفحة الرسمية فقط، ثم يحفظ ما تلصقه أنت ويختبره فعلياً.",
                        color = WizardSilver, fontSize = 14.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(WizardPanelSoft)
                            .border(1.dp, WizardGoldSoft, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    )

                    when {
                        !loaded -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(color = WizardGold, modifier = Modifier.size(22.dp))
                            Text("أقرأ حالة الوكلاء الحقيقية…", color = WizardMuted, fontSize = 14.sp)
                        }
                        disabled.isEmpty() -> Text(
                            "كل الوكلاء لديهم مفاتيح محفوظة؛ لا وكيل معطّلاً يحتاج تفعيلاً الآن. ✓",
                            color = WizardGreen, fontSize = 15.sp, fontWeight = FontWeight.Bold
                        )
                        else -> {
                            Text(
                                "اختر وكيلاً معطّلاً (المجاني الحقيقي مقترح أولاً):",
                                color = WizardSilver, fontSize = 15.sp, fontWeight = FontWeight.Bold
                            )
                            disabled.forEach { item ->
                                val itemOffer = FreeKeyCatalog.suggestionFor(item)
                                val isSelected = item.agent.id == selected?.agent?.id
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isSelected) WizardPanel else WizardPanelSoft)
                                        .border(
                                            if (isSelected) 2.dp else 1.dp,
                                            if (isSelected) WizardGold else WizardGoldSoft,
                                            RoundedCornerShape(12.dp)
                                        )
                                        .clickable(enabled = !busy) {
                                            selectedAgentId = item.agent.id
                                            resultOk = null
                                            resultMessage = null
                                        }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "${item.agent.displayName} — ${item.agent.provider.title}",
                                            color = WizardSilver, fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            itemOffer.kindLabelAr,
                                            color = if (itemOffer.hasGuaranteedFree) WizardGreen else WizardRed,
                                            fontSize = 12.sp, fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Text(item.statusAr, color = WizardMuted, fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (selected != null && offer != null) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(WizardPanel)
                                .border(1.dp, WizardGoldSoft, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "تفعيل ${selected.agent.displayName} عبر ${offer.provider.title}",
                                color = WizardGold, fontSize = 17.sp, fontWeight = FontWeight.Bold
                            )
                            Text(offer.freeOfferAr, color = WizardSilver, fontSize = 14.sp)
                            Text("الحدود: ${offer.limitsAr}", color = WizardMuted, fontSize = 13.sp)
                            Text(
                                "المصدر الرسمي: ${offer.officialSourceLabelAr}\n${offer.officialSourceUrl}",
                                color = WizardMuted, fontSize = 12.sp
                            )
                            Text(
                                "الخطوات (تنفذها بنفسك):",
                                color = WizardSilver, fontSize = 14.sp, fontWeight = FontWeight.Bold
                            )
                            offer.stepsAr.forEachIndexed { index, step ->
                                Text("${index + 1}. $step", color = WizardSilver, fontSize = 13.sp)
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { webUrl = offer.apiKeysUrl },
                                    enabled = !busy,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = WizardGold, contentColor = Color(0xFF1B1405)
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) { Text("فتح صفحة المفاتيح الرسمية", fontWeight = FontWeight.Bold) }
                                OutlinedButton(
                                    onClick = { webUrl = offer.signInUrl },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f)
                                ) { Text("تسجيل الدخول الرسمي", color = WizardGold) }
                            }
                            Text(
                                "صفحة المفاتيح: ${offer.apiKeysUrl}",
                                color = WizardMuted, fontSize = 11.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )

                            OutlinedTextField(
                                value = keyInput,
                                onValueChange = { keyInput = it },
                                enabled = !busy,
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                label = { Text("الصق مفتاح ${offer.provider.title} هنا بنفسك") },
                                placeholder = { Text("المفتاح الذي نسخته من الصفحة الرسمية") },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = WizardSilver,
                                    unfocusedTextColor = WizardSilver,
                                    focusedBorderColor = WizardGold,
                                    unfocusedBorderColor = WizardGoldSoft,
                                    focusedLabelColor = WizardGold,
                                    unfocusedLabelColor = WizardMuted,
                                    cursorColor = WizardGold
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    val agent = selected.agent
                                    val provider = agent.provider
                                    val pasted = keyInput.trim()
                                    if (pasted.length < 8) {
                                        resultOk = false
                                        resultMessage = "المفتاح الملصق قصير جداً أو فارغ؛ انسخ المفتاح كاملاً " +
                                            "من صفحة ${provider.title} الرسمية ثم الصقه هنا. لم يُحفظ شيء."
                                        return@Button
                                    }
                                    busy = true
                                    resultOk = null
                                    resultMessage = "أحفظ المفتاح مشفراً ثم أختبر اتصالاً حقيقياً بـ${provider.title}…"
                                    scope.launch {
                                        val outcome = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val keyId = settings.keyId(provider)
                                                vault.put(provider, keyId, pasted)
                                                // يُمسح الحقل فور نجاح الحفظ، قبل نتيجة الاختبار.
                                                withContext(Dispatchers.Main) { keyInput = "" }
                                                val config = ProviderConfig(
                                                    provider, settings.model(provider), keyId
                                                )
                                                val test = AiProviderClient(vault).test(config)
                                                ProviderReadinessStore(context.applicationContext)
                                                    .record(config, vault.get(provider, keyId), test)
                                                test
                                            }
                                        }
                                        busy = false
                                        outcome.fold(
                                            onSuccess = { test ->
                                                if (test.ok) {
                                                    resultOk = true
                                                    resultMessage = "✓ فُعِّل ${agent.displayName}: ${test.message}"
                                                    refreshAvailability()
                                                    onActivated(agent.id)
                                                } else {
                                                    resultOk = false
                                                    resultMessage = "حُفظ المفتاح لكن فشل اختبار الاتصال، " +
                                                        "ولم يُحذف المفتاح: ${test.message} " +
                                                        "صحّح السبب ثم أعد المحاولة أو اختبر من الإعدادات."
                                                    refreshAvailability()
                                                }
                                            },
                                            onFailure = { error ->
                                                resultOk = false
                                                resultMessage = "تعذّر حفظ المفتاح: " +
                                                    "${error.message ?: error.javaClass.simpleName}. " +
                                                    "تأكد أنك لصقت مفتاح ${provider.title} كاملاً ثم أعد المحاولة."
                                            }
                                        )
                                    }
                                },
                                enabled = !busy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = WizardGold, contentColor = Color(0xFF1B1405)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (busy) {
                                    CircularProgressIndicator(
                                        color = Color(0xFF1B1405), modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.size(8.dp))
                                }
                                Text("حفظ واختبار وتفعيل", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    resultMessage?.let { message ->
                        Text(
                            message,
                            color = when (resultOk) {
                                true -> WizardGreen
                                false -> WizardRed
                                null -> WizardMuted
                            },
                            fontSize = 14.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(WizardPanelSoft)
                                .border(1.dp, WizardGoldSoft, RoundedCornerShape(12.dp))
                                .padding(12.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

/**
 * WebView داخلي حقيقي للصفحة الرسمية: JavaScript مفعّل، كوكيز جلسة آرام
 * (تُحفظ ولا تُمسح)، شريط عنوان يعرض الرابط الحالي، رجوع/تقدم/إغلاق،
 * وإرشاد الخطوات أسفله. لا اعتراض لبيانات الدخول ولا قراءة للمفتاح من الصفحة.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OfficialPageWebView(
    startUrl: String,
    stepsAr: List<String>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var currentUrl by remember(startUrl) { mutableStateOf(startUrl) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }

    val webView = remember(startUrl) {
        CookieManager.getInstance().setAcceptCookie(true)
        WebView(context).apply {
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    loading = true
                    if (!url.isNullOrBlank()) currentUrl = url
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    loading = false
                    if (!url.isNullOrBlank()) currentUrl = url
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                    CookieManager.getInstance().flush()
                }
            }
            loadUrl(startUrl)
        }
    }
    DisposableEffect(webView) {
        onDispose {
            CookieManager.getInstance().flush()
            webView.stopLoading()
            webView.destroy()
        }
    }

    Column(modifier.background(WizardBg)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(WizardPanel)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = onClose) { Text("إغلاق", color = WizardGold) }
            OutlinedButton(
                onClick = { if (webView.canGoBack()) webView.goBack() },
                enabled = canGoBack
            ) { Text("رجوع", color = WizardGold) }
            OutlinedButton(
                onClick = { if (webView.canGoForward()) webView.goForward() },
                enabled = canGoForward
            ) { Text("تقدم", color = WizardGold) }
            if (loading) {
                CircularProgressIndicator(color = WizardGold, modifier = Modifier.size(18.dp))
            }
        }
        Text(
            currentUrl,
            color = WizardMuted, fontSize = 11.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .background(WizardPanelSoft)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
        AndroidView(factory = { webView }, modifier = Modifier.weight(1f).fillMaxWidth())
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 170.dp)
                .background(WizardPanel)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                "سجّل دخولك وأنشئ المفتاح وانسخه بنفسك، ثم أغلق الصفحة والصقه في الحقل الآمن:",
                color = WizardGold, fontSize = 13.sp, fontWeight = FontWeight.Bold
            )
            stepsAr.forEachIndexed { index, step ->
                Text("${index + 1}. $step", color = WizardSilver, fontSize = 12.sp)
            }
        }
    }
}
