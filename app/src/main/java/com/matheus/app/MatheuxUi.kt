package com.matheus.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.*
import com.matheus.app.ai.activation.FreeKeyActivationWizard
import com.matheus.app.api.ApiDiscovery
import com.matheus.app.crypto.CryptoLab
import com.matheus.app.secrets.SecretDiscovery
import com.matheus.app.webapi.HttpRequestSpec
import com.matheus.app.webapi.HttpWorkbench
import com.matheus.app.webapi.WebsiteInspector
import com.matheus.app.apk.ApkEditor
import com.matheus.app.apk.DexExplorer
import com.matheus.app.apk.FunctionExplainer
import com.matheus.app.crypto.FileDecryptor
import com.matheus.app.background.AssistantNotifications
import com.matheus.app.background.MatheusBackgroundService
import com.matheus.app.security.SecurityTools
import com.matheus.app.security.AppTranslator
import com.matheus.app.ai.catalog.AppCatalog
import com.matheus.app.ai.internet.InternetAgentRunner
import com.matheus.app.ai.internet.InternetCommandParser
import com.matheus.app.ai.internet.InternetIntent
import com.matheus.app.ai.internet.InternetLimits
import com.matheus.app.ai.internet.InternetScope
import com.matheus.app.ai.repair.SelfRepairEngine
import com.matheus.app.ai.repair.SelfRepairIntent
import com.matheus.app.ai.workshop.WorkshopBridge
import com.matheus.app.ai.workshop.WorkshopBridgeIntent
import com.matheus.app.ui.AgentSpeaker
import com.matheus.app.ui.AppScreen
import com.matheus.app.ui.CatalogQuestionDetector
import com.matheus.app.ui.InternetScopeNeed
import com.matheus.app.ui.SwipeToReplyBox
import com.matheus.app.ui.TaskIntentDetector
import com.matheus.app.ui.VoiceInputController
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ChatBg = Color(0xFF07120E)
private val ChatPanel = Color(0xFF10201A)
private val BubbleMine = Color(0xFF0B4F3A)
private val BubbleTheirs = Color(0xFF13231D)
private val BubbleTool = Color(0xFF0E1B16)
private val ChatMuted = Color(0xFF9DB4A8)
private val ChatSilver = Color(0xFFF2EFE6)
private val ChatAccent = Color(0xFF1DBE8B)
private val ChatGold = Color(0xFFC9A44C)
private val ChatGoldSoft = Color(0xFF8A7134)

@Composable
private fun ProviderStatusDot(linked: Boolean, unreadable: Boolean = false) {
    Box(
        Modifier.size(10.dp).clip(CircleShape).background(
            when {
                linked -> Color(0xFF2ECC71)
                unreadable -> Color(0xFFF5B041)
                else -> Color(0xFFE74C3C)
            }
        )
    )
}

/**
 * صفحة المزودين: بطاقة لكل مزود (نقطة خضراء = مفتاح محفوظ، حمراء = غير مربوط)
 * مع بحث، وتفاصيل مزود واحد مختار في كل مرة: المفتاح، النموذج (قائمة حية
 * قابلة للبحث من API المزود + نموذج مخصص)، وحالة اختبار الاتصال الفعلي.
 */
@Composable
fun AiProvidersDashboard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    val settings = remember(context) { MatheuxSettingsStore(context) }
    val readinessStore = remember(context) { ProviderReadinessStore(context) }
    val modelCache = remember(context) { ProviderModelCacheStore(context) }
    var selected by remember { mutableStateOf(settings.provider()) }
    var keyId by remember { mutableStateOf(settings.keyId(selected)) }
    var key by remember { mutableStateOf("") }
    // يُقرأ المحفوظ الخام قبل settings.model() الذي يرحّل المُوقف ويعيد كتابته، لإبلاغ آرام.
    val rawSavedModel = remember(selected) {
        context.getSharedPreferences("matheux_settings", android.content.Context.MODE_PRIVATE)
            .getString("model:${selected.name}", null)
    }
    var model by remember { mutableStateOf(settings.model(selected)) }
    var visible by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(settings.connection(selected).orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var providerQuery by remember { mutableStateOf("") }
    var modelQuery by remember { mutableStateOf("") }
    var customModel by remember { mutableStateOf("") }
    var modelList by remember { mutableStateOf<ModelListResult?>(null) }
    var fetchingModels by remember { mutableStateOf(false) }
    // «تقرير النظام» معطّل افتراضياً؛ يفعّله آرام من هنا متى شاء.
    var systemReportEnabled by remember {
        mutableStateOf(SystemReportSettings.isEnabled(context))
    }
    var showActivationWizard by remember { mutableStateOf(false) }
    var smartKey by remember { mutableStateOf("") }
    var smartBusy by remember { mutableStateOf(false) }
    var smartResult by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun fetchModels(provider: AiProvider, id: String) {
        if (fetchingModels) return
        scope.launch {
            fetchingModels = true
            try {
                val result = withContext(Dispatchers.IO) {
                    AiProviderClient(vault).listModels(ProviderConfig(provider, settings.model(provider), id.ifBlank { "default" }))
                }
                if (provider == selected) {
                    modelList = result
                    if (result.isLive) modelCache.save(provider, result)
                    status = result.message
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (provider == selected) status = error.message ?: "تعذّر جلب النماذج" }
            finally { fetchingModels = false }
        }
    }

    // تبديل المزود لا يمسح شيئاً محفوظاً؛ حقول الإدخال فقط تفرغ حتى لا يُلصق مفتاح مزود في آخر.
    // تظهر القائمة المخزنة مؤقتاً فوراً، وتُجلب الحية تلقائياً إن وُجد مفتاح (أو نهاية عامة) وقدمت المخزنة.
    LaunchedEffect(selected) {
        model = settings.model(selected); keyId = settings.keyId(selected); key = ""
        customModel = ""; modelQuery = ""
        status = settings.connection(selected).orEmpty()
        modelList = modelCache.load(selected)
        val hasKey = runCatching { vault.has(selected, settings.keyId(selected)) }.getOrDefault(false)
        if ((hasKey || ProviderModelCatalog.publicWithoutKey(selected)) && modelCache.isStale(selected)) {
            fetchModels(selected, settings.keyId(selected))
        }
    }
    val savedState: ApiKeyVault.KeyState = remember(selected, keyId, refresh) {
        runCatching { vault.state(selected, keyId.ifBlank { "default" }) }.getOrDefault(ApiKeyVault.KeyState.UNREADABLE)
    }
    // حالة كل مزود لبطاقاته: مربوط بمفتاح أم لا، ونموذجه الحالي، وجاهزيته المختبرة.
    val providerStates = remember(refresh, selected, model) {
        AiProvider.values().associateWith { provider ->
            val id = settings.keyId(provider)
            Triple(
                runCatching { vault.state(provider, id) }.getOrDefault(ApiKeyVault.KeyState.UNREADABLE),
                settings.model(provider),
                readinessStore.readiness(provider, settings.model(provider), id, vault)
            )
        }
    }
    val linkedCount = providerStates.values.count { it.first == ApiKeyVault.KeyState.SAVED }
    val shownProviders = ProviderModelCatalog.filterProviders(providerQuery)
    val allModels = modelList?.models ?: selected.fallbackModels
    val shownModels = ProviderModelCatalog.filter(allModels, modelQuery)

    LazyColumn(modifier.fillMaxSize().background(ChatBg).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Text("MATHEUX", color = ChatMuted, fontSize = 12.sp); Text("مزودو الذكاء الاصطناعي", color = Color.White, fontSize = 24.sp) }
        item {
            // Batch 14 item 7: editable confirmed user name.
            var nameDraft by remember {
                mutableStateOf(com.matheus.app.ai.UserIdentity.name)
            }
            var nameStatus by remember { mutableStateOf("") }
            Surface(
                color = ChatPanel, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, ChatGoldSoft, RoundedCornerShape(14.dp))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        "👤 اسمك الذي يعرفك به الوكلاء",
                        color = ChatGold, fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it },
                            label = { Text("اسمك الحقيقي") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = ChatGold,
                                unfocusedBorderColor = ChatGoldSoft,
                                focusedTextColor = ChatSilver,
                                unfocusedTextColor = ChatSilver
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = {
                            val saved = com.matheus.app.ai.UserIdentity
                                .confirm(context, nameDraft)
                            nameStatus = if (saved != null)
                                "✅ سيعرفك الوكلاء باسم «$saved» من الآن"
                            else "أدخل اسماً صحيحاً (حروف ومسافات، 2–40 حرفاً)"
                        }) { Text("حفظ") }
                    }
                    if (nameStatus.isNotBlank()) {
                        Text(nameStatus, color = ChatMuted, fontSize = 11.5.sp)
                    }
                }
            }
        }
        item {
            Text(
                "مربوط بمفتاح: $linkedCount من ${AiProvider.values().size} مزوداً (النقطة الخضراء = مفتاح محفوظ، الحمراء = غير مربوط). " +
                    "اختر مزوداً واحداً لتعديل مفتاحه ونموذجه واختبار اتصاله. تُحفظ المفاتيح مشفّرة محلياً " +
                    "(Android Keystore + AES-GCM) ولا تظهر كاملة؛ «جاهز» تعني نجاح اختبار اتصال فعلي بنفس المفتاح والنموذج.",
                color = ChatMuted, fontSize = 12.sp, lineHeight = 18.sp
            )
        }
        item {
            Surface(
                color = ChatPanel, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, ChatAccent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("تقرير النظام", color = Color.White,
                            fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            if (systemReportEnabled)
                                "مفعّل: تظهر بطاقات «⚙ تقرير النظام» الكاملة في ورشة الوكلاء وتُولَّد بعد التنفيذ."
                            else
                                "معطّل (الافتراضي): لا تظهر تقارير النظام ولا تُولَّد تلقائياً؛ " +
                                    "يظهر ملخص قصير فقط. فعّله هنا لعرض التقارير الكاملة.",
                            color = ChatMuted, fontSize = 11.sp, lineHeight = 16.sp
                        )
                    }
                    Switch(
                        checked = systemReportEnabled,
                        onCheckedChange = { enabled ->
                            systemReportEnabled = enabled
                            SystemReportSettings.setEnabled(context, enabled)
                            status = if (enabled) "فُعّل تقرير النظام"
                                else "عُطّل تقرير النظام"
                        }
                    )
                }
            }
        }
        item {
            Surface(
                color = ChatPanel, shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.5.dp, ChatGold, RoundedCornerShape(16.dp))
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🔑 إضافة مفتاح ذكية — الصقه فقط", color = Color.White,
                        fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "الصق أي مفتاح API هنا فقط: يتعرف التطبيق على مزوده من صيغته، " +
                            "يتحقق منه بطلب خفيف رسمي ثم يجرّب نماذجه المرشحة، ويختار " +
                            "أفضل نموذج عامل ويحفظ المفتاح مشفراً بعد نجاحه فقط. " +
                            "لا يُعرض المفتاح ولا يُحفظ إن فشل.",
                        color = ChatMuted, fontSize = 11.sp, lineHeight = 16.sp
                    )
                    OutlinedTextField(
                        smartKey, { smartKey = it.trim() },
                        label = { Text("المفتاح") }, singleLine = true,
                        visualTransformation =
                            androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = !smartBusy && smartKey.length >= 12,
                        onClick = {
                            val pasted = smartKey
                            smartBusy = true
                            smartResult = "جارٍ التعرف على المزود والتحقق الرسمي…"
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    com.matheus.app.ai.workshop.SmartKeyIntake
                                        .probeAndInstall(pasted, vault, settings, readinessStore,
                                            com.matheus.app.ai.workshop.KeyPoolStore(context))
                                }
                                smartBusy = false
                                smartResult = outcome
                                if (outcome.startsWith("✓")) {
                                    smartKey = ""
                                    refresh++
                                }
                            }
                        }
                    ) {
                        Text(if (smartBusy) "جارٍ الفحص…" else "تعرّف وفعّل تلقائياً")
                    }
                    if (smartResult.isNotBlank()) {
                        Text(smartResult, color = ChatSilver, fontSize = 12.sp,
                            lineHeight = 18.sp)
                    }
                }
            }
        }
        item {
            Surface(
                color = ChatPanel, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, ChatAccent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .clickable { showActivationWizard = !showActivationWizard }
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("تفعيل الوكلاء المعطّلين بمفتاح مجاني رسمي", color = Color.White,
                        fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        "الوكلاء يجهّزون لك الصفحة الرسمية وخطواتها؛ أنت وحدك تسجل الدخول وتضع المفتاح، " +
                            "ثم يُختبر الاتصال فعلياً ويُفعَّل الوكيل. اضغط للفتح/الإغلاق.",
                        color = ChatMuted, fontSize = 11.sp, lineHeight = 16.sp
                    )
                }
            }
        }
        if (showActivationWizard) item {
            FreeKeyActivationWizard(
                modifier = Modifier.fillMaxWidth(),
                onActivated = { refresh++ }
            )
        }
        // بند 3: مفتاح من إعدادات وكيل مختار (يُختبر ضد مزوّده ويفعّله فوراً).
        item {
            com.matheus.app.ai.connectors.AgentKeySection(onChanged = { refresh++ })
        }
        // بند 6: لصق أكثر من 10 مفاتيح في حقل واحد (استخراج/اختبار/دمج/توزيع عادل).
        item {
            com.matheus.app.ai.connectors.BulkKeysSection(onChanged = { refresh++ })
        }
        // بند 2: الموصّلات (بحث، متوفرة/متصلة، فئات، اختبار رسمي، أدوات للوكلاء).
        item {
            com.matheus.app.ai.connectors.ConnectorsSection(onChanged = { refresh++ })
        }
        item {
            OutlinedTextField(
                providerQuery, { providerQuery = it.take(60) },
                label = { Text("بحث عن مزود") }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (shownProviders.isEmpty()) item { Text("لا مزود يطابق «$providerQuery».", color = ChatMuted, fontSize = 12.sp) }
        items(shownProviders) { provider ->
            val (state, providerModel, readiness) = providerStates.getValue(provider)
            val isSelected = provider == selected
            Surface(
                color = if (isSelected) Color(0xFF16382A) else ChatPanel,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(if (isSelected) 1.5.dp else 0.dp, if (isSelected) ChatAccent else Color.Transparent, RoundedCornerShape(14.dp))
                    .clickable { selected = provider }
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ProviderStatusDot(state == ApiKeyVault.KeyState.SAVED, state == ApiKeyVault.KeyState.UNREADABLE)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(provider.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            when (state) {
                                ApiKeyVault.KeyState.SAVED -> "مربوط بمفتاح • النموذج: $providerModel"
                                ApiKeyVault.KeyState.UNREADABLE -> "مفتاح محفوظ تعذّر فك تشفيره • النموذج: $providerModel"
                                ApiKeyVault.KeyState.MISSING -> "غير مربوط — لا مفتاح محفوظ"
                            },
                            color = ChatMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (state == ApiKeyVault.KeyState.SAVED) {
                            Text(
                                if (readiness.isReady) "✓ مختبر فعلياً وجاهز" else "لم يُختبر الاتصال بعد",
                                color = if (readiness.isReady) Color(0xFF8FE0A7) else Color(0xFFFFD08A),
                                fontSize = 11.sp
                            )
                        }
                    }
                    if (isSelected) Text("المختار", color = ChatAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // ---------- تفاصيل المزود المختار وحده ----------
        item {
            val readiness = remember(selected, keyId, model, refresh) {
                readinessStore.readiness(selected, model, keyId.ifBlank { "default" }, vault)
            }
            Surface(color = ChatPanel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ProviderStatusDot(savedState == ApiKeyVault.KeyState.SAVED, savedState == ApiKeyVault.KeyState.UNREADABLE)
                        Text("إعداد ${selected.title}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Text(
                        "المفتاح: " + when (savedState) {
                            ApiKeyVault.KeyState.SAVED -> "محفوظ (${vault.masked(selected, keyId.ifBlank { "default" })}) — لا حاجة لإدخاله مجدداً"
                            ApiKeyVault.KeyState.UNREADABLE -> "محفوظ لكن تعذّر فك تشفيره (تغيّر Keystore الجهاز؟)؛ لم يُحذف، أدخل مفتاحاً جديداً لاستبداله"
                            ApiKeyVault.KeyState.MISSING -> "لا يوجد مفتاح محفوظ لهذا المزود بعد"
                        },
                        color = if (savedState == ApiKeyVault.KeyState.SAVED) Color(0xFF8FE0A7) else Color(0xFFFFD08A),
                        fontSize = 12.sp, lineHeight = 17.sp
                    )
                    Text("النموذج الحالي: $model", color = ChatSilver, fontSize = 12.sp)
                    Text(
                        "اختبار الاتصال: ${readiness.arabicLabel()}",
                        color = if (readiness.isReady) Color(0xFF8FE0A7) else Color(0xFFFFD08A),
                        fontSize = 12.sp, lineHeight = 17.sp
                    )
                    AiModelResolver.migrationNotice(selected, rawSavedModel)?.let { notice ->
                        Text("⚠ $notice", color = Color(0xFFFFD08A), fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        }
        item { OutlinedTextField(keyId, { keyId = it.take(40) }, label = { Text("معرّف المفتاح") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { OutlinedTextField(key, { key = it.take(4096) }, label = { Text(if (savedState == ApiKeyVault.KeyState.SAVED) "API Key جديد (اختياري للاستبدال)" else "API Key") }, singleLine = true, visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ visible = !visible }) { Text(if (visible) "إخفاء" else "إظهار") } }) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = key.trim().length >= 8 && keyId.isNotBlank(), onClick = {
                    runCatching {
                        vault.put(selected, keyId.trim(), key); settings.select(selected, model, keyId.trim())
                        key = ""; refresh++
                        status = "تم حفظ المفتاح نهائياً والتحقق من قراءته — الحالة الآن «مفتاح محفوظ لم يُختبر» حتى ينجح اختبار الاتصال الفعلي"
                        fetchModels(selected, keyId.trim())
                    }.onFailure { status = it.message ?: "فشل الحفظ" }
                }, modifier = Modifier.weight(1f)) { Text("حفظ المفتاح") }
                OutlinedButton(enabled = savedState != ApiKeyVault.KeyState.MISSING, onClick = { vault.delete(selected, keyId.ifBlank { "default" }); readinessStore.clear(selected, keyId.ifBlank { "default" }); key = ""; refresh++; status = "تم حذف المفتاح ونتيجة اختباره" }, modifier = Modifier.weight(1f)) { Text("حذف") }
            }
        }
        item {
            // Multi-key pool for this provider (e.g. 10 Gemini keys):
            // encrypted storage, labels, state without revealing keys,
            // fair rotation + automatic failover across the pool.
            val poolStore = remember(context) {
                com.matheus.app.ai.workshop.KeyPoolStore(context)
            }
            val pooled = remember(selected, refresh) { poolStore.forProvider(selected) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "🗝 مجمّع مفاتيح ${selected.title} (${pooled.size + if (savedState == ApiKeyVault.KeyState.SAVED) 1 else 0})",
                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp
                )
                Text(
                    "أضف مفاتيح متعددة لنفس المزود؛ تُحفظ مشفرة وتُدوَّر بعدالة " +
                        "على الوكلاء، وإذا بلغ مفتاح حده/رصيده يُتجاوز تلقائياً للتالي. " +
                        "المفتاح الذكي أعلاه يضيف للمجمّع تلقائياً إن وُجد مفتاح أساسي.",
                    color = ChatMuted, fontSize = 11.sp, lineHeight = 16.sp
                )
                if (savedState == ApiKeyVault.KeyState.SAVED) {
                    Text("• المفتاح الأساسي (${keyId.ifBlank { "default" }}) — محفوظ مشفراً",
                        color = ChatSilver, fontSize = 12.sp)
                }
                pooled.forEach { entry ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "• ${entry.label} — " +
                                if (vault.has(selected, entry.keyId)) "محفوظ مشفراً ✓"
                                else "غير قابل للقراءة ⚠",
                            color = ChatSilver, fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            poolStore.remove(selected, entry.keyId, vault)
                            refresh++
                            status = "حُذف «${entry.label}» من المجمّع"
                        }) { Text("حذف", color = Color(0xFFFF8A8A), fontSize = 12.sp) }
                    }
                }
                Button(
                    enabled = key.trim().length >= 8,
                    onClick = {
                        runCatching {
                            val entry = poolStore.add(selected, "")
                            vault.put(selected, entry.keyId, key.trim())
                            key = ""; refresh++
                            status = "أُضيف «${entry.label}» إلى مجمّع ${selected.title} مشفراً؛ سيُدوَّر بعدالة مع بقية المفاتيح"
                        }.onFailure { status = it.message ?: "فشل إضافة المفتاح للمجمّع" }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("إضافة المفتاح المكتوب أعلاه إلى المجمّع") }
            }
        }

        // ---------- النماذج: قائمة حية قابلة للبحث + مخصص ----------
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("نماذج ${selected.title}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    modelList?.message
                        ?: "لم تُجلب القائمة الحية بعد؛ تُعرض نماذج موثقة مقترحة. احفظ المفتاح واضغط «جلب النماذج» للقائمة الكاملة من API المزود.",
                    color = ChatMuted, fontSize = 11.sp, lineHeight = 16.sp
                )
                OutlinedButton(
                    enabled = !fetchingModels,
                    onClick = { fetchModels(selected, keyId) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (fetchingModels) "جارٍ جلب النماذج…" else "جلب / تحديث قائمة النماذج من API") }
                OutlinedTextField(
                    modelQuery, { modelQuery = it.take(80) },
                    label = { Text("بحث في النماذج (${allModels.size})") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (shownModels.isEmpty()) item { Text("لا نموذج يطابق «$modelQuery» في القائمة المعروضة؛ جرّب بحثاً آخر أو أدخل نموذجاً مخصصاً بالأسفل.", color = ChatMuted, fontSize = 12.sp) }
        items(shownModels.take(200)) { candidate ->
            val isCurrent = candidate == model
            Surface(
                color = if (isCurrent) Color(0xFF16382A) else ChatPanel,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().clickable {
                    model = candidate
                    settings.select(selected, candidate, keyId)
                    refresh++
                    status = "اختير النموذج «$candidate» لمزود ${selected.title} وحُفظ (أصبح المزود النشط)؛ اختبر الاتصال للتأكد من صلاحيته لمفتاحك."
                }
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(candidate, color = if (isCurrent) Color(0xFF8FE0A7) else ChatSilver, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (isCurrent) Text("✓ الحالي", color = ChatAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (shownModels.size > 200) item { Text("تُعرض أول 200 من ${shownModels.size} نموذجاً مطابقاً؛ ضيّق البحث لعرض الباقي.", color = ChatMuted, fontSize = 11.sp) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    customModel, { customModel = it.take(160) },
                    label = { Text("نموذج مخصص (أي اسم نموذج يدعمه المزود)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    enabled = customModel.isNotBlank(),
                    onClick = {
                        val chosen = customModel.trim()
                        model = chosen
                        settings.select(selected, chosen, keyId)
                        refresh++
                        status = "حُفظ النموذج المخصص «$chosen» لمزود ${selected.title} (أصبح المزود النشط)؛ اختبر الاتصال للتأكد منه."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("استخدام النموذج المخصص") }
            }
        }
        item {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try {
                        settings.select(selected, model, keyId)
                        val config = ProviderConfig(selected, model, keyId.ifBlank { "default" })
                        val result = withContext(Dispatchers.IO) { AiProviderClient(vault).test(config) }
                        // نتيجة الاختبار الفعلي تُحفظ مربوطة ببصمة المفتاح والنموذج لتحديد «جاهز».
                        readinessStore.record(config, vault.get(selected, config.keyId), result)
                        // نجاح ببديل عند تعذّر المطلوب: يُحفظ البديل الصالح مكان النموذج الميت.
                        if (result.ok && result.modelUsed != null && result.modelUsed != model) {
                            model = result.modelUsed; settings.select(selected, result.modelUsed, keyId)
                        }
                        refresh++
                        status = result.message; settings.setConnection(selected, result.message)
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { status = error.message ?: "فشل اختبار الاتصال" }
                    finally { busy = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ الاختبار…" else "اختبار الاتصال وحفظ الإعداد") }
        }
        if (status.isNotBlank()) item { Text(status, color = if (status.contains("ناجح") || status.contains("نهائياً") || status.contains("حية")) Color(0xFF8FE0A7) else Color(0xFFFFD08A), fontSize = 12.sp, lineHeight = 17.sp) }
        item {
            val memoryStore = remember(context) { UserMemoryStore(context) }
            var memoryCount by remember { mutableIntStateOf(memoryStore.count()) }
            Surface(color = ChatPanel, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("الخلفية والإشعارات والذاكرة", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        "يعمل Matheus بخدمة أمامية حتى تصلك رسائل Matheux بإشعار هاتف وبانر داخل التطبيق. " +
                            "الإشعار المنبثق فوق التطبيقات الأخرى اختياري ويحتاج إذن «الظهور فوق التطبيقات» من النظام. " +
                            "قيود بطارية بعض الشركات قد توقف الخلفية رغم ذلك.",
                        color = ChatMuted, fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { MatheusBackgroundService.start(context); status = "بدأت خدمة الخلفية" }, modifier = Modifier.weight(1f)) { Text("تشغيل الخلفية") }
                        OutlinedButton(onClick = { MatheusBackgroundService.stop(context); status = "أُوقفت خدمة الخلفية" }, modifier = Modifier.weight(1f)) { Text("إيقافها") }
                    }
                    OutlinedButton(
                        onClick = {
                            if (AssistantNotifications.canOverlay(context)) status = "إذن الإشعار المنبثق فوق التطبيقات ممنوح"
                            else runCatching { context.startActivity(AssistantNotifications.overlayPermissionIntent(context)) }
                                .onFailure { status = "تعذّر فتح إعدادات الإذن: ${it.message}" }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("إذن الإشعار المنبثق فوق التطبيقات (اختياري)") }
                    Text("ذاكرة التفضيلات المحلية: $memoryCount حقيقة (دون أسرار)", color = ChatMuted, fontSize = 12.sp)
                    OutlinedButton(
                        onClick = { memoryStore.clear(); memoryCount = 0; status = "تم مسح ذاكرة التفضيلات" },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("مسح الذاكرة") }
                }
            }
        }
    }
}

internal data class CommandOutcome(
    val text: String,
    val evidenceIds: List<String> = emptyList(),
    val suggestions: List<String> = emptyList(),
    /** Catalogue navigation target offered as a button under the chat. */
    val navScreen: AppScreen? = null,
    val navLabel: String? = null
)

/** An internet order waiting for explicit authorized-scope confirmation. */
internal data class PendingScopeConfirmation(
    val intent: InternetIntent,
    val host: String,
    val originalText: String
)

/** Local commands that actually execute a tool (pin-worthy tasks). */
internal fun isExecutableCommand(command: MatheuxCommand?): Boolean = when (command) {
    null, MatheuxCommand.Help, MatheuxCommand.ExplainLast,
    MatheuxCommand.ShowMemory, MatheuxCommand.ClearMemory,
    MatheuxCommand.SecurityToolsCatalog -> false
    else -> true
}

/** Internet order for this message, or null for natural discussion.
 *  A bare URL inside a question ("ما رأيك في https://…؟") stays a
 *  discussion; explicit search/open/download/inspect orders and
 *  browsing tasks route to the internet agent before the provider. */
internal fun resolveInternetIntent(text: String): InternetIntent? {
    val intent = InternetCommandParser.parse(text) ?: return null
    if (intent is InternetIntent.Task && text.contains("http")) {
        val question = Regex("(?i)^\\s*(كيف|ما|ماذا|لماذا|هل|what|why|how|is|are)\\b")
            .containsMatchIn(text.trim())
        if (question) return null
    }
    return intent
}

/** Internet runner bound to the provider chosen in Settings. */
internal fun buildInternetRunner(
    context: android.content.Context,
    vault: ApiKeyVault,
    settings: MatheuxSettingsStore,
    scope: InternetScope = InternetScope()
): InternetAgentRunner {
    val provider = settings.provider()
    return InternetAgentRunner(
        AiProviderClient(vault),
        ProviderConfig(provider, settings.model(provider), settings.keyId(provider)),
        File(context.filesDir, "internet-downloads"),
        InternetLimits(),
        scope
    )
}

/** تنفيذ حقيقي للأوامر عبر محركات التطبيق الحالية. */
internal fun executeCommand(command: MatheuxCommand, report: ApkReport?, frida: FridaEngine?, workDir: File): CommandOutcome = when (command) {
    MatheuxCommand.Help -> CommandOutcome(MatheuxCommandParser.helpText, suggestions = listOf("افحص التطبيق", "استخرج API", "حالة فريدا"))
    is MatheuxCommand.Decode -> MatheuxTextTools.decode(command.kind, command.input)
        .fold({ CommandOutcome("نتيجة فك ${command.kind}:\n$it") }, { CommandOutcome("تعذّر الفك: ${it.message}") })
    is MatheuxCommand.Encode -> MatheuxTextTools.encode(command.kind, command.input)
        .fold({ CommandOutcome("نتيجة ترميز ${command.kind}:\n$it") }, { CommandOutcome("تعذّر الترميز: ${it.message}") })
    is MatheuxCommand.Hash -> MatheuxTextTools.hash(command.algorithm, command.input)
        .fold({ CommandOutcome("${command.algorithm.uppercase()}:\n$it") }, { CommandOutcome("تعذّر الهاش: ${it.message}") })
    MatheuxCommand.FridaStatus -> {
        val engine = frida ?: return CommandOutcome("محرك Frida غير متاح في هذه الشاشة.")
        val status = engine.inspect()
        CommandOutcome(
            "حالة Frida: ${status.state}\n${status.message}" +
                (status.version?.let { "\nالإصدار: $it" } ?: "") +
                (status.host?.let { "\nEndpoint: $it:${status.port}" } ?: ""),
            suggestions = listOf("افحص التطبيق", "الأدلة")
        )
    }
    is MatheuxCommand.WebsiteScan -> {
        // Authorized defensive inspection: discovered APIs + header/TLS/cookie/CORS
        // findings with evidence and remediation. No exploitation is performed.
        WebsiteInspector.inspectCached(command.url).fold(
            { report ->
                val headerResult = SecurityTools.analyzeWebsiteHeaders(report)
                val tlsResult = report.tls?.let { SecurityTools.evaluateTls(report.finalUrl, it) }
                CommandOutcome(
                    buildString {
                        appendLine(report.render())
                        appendLine()
                        appendLine(headerResult.render())
                        tlsResult?.let { appendLine(); appendLine(it.render()) }
                    },
                    report.evidence.map { it.id },
                    listOf("اشرح لي", "أدوات الأمن")
                )
            },
            { CommandOutcome("تعذّر فحص الموقع: ${it.message ?: it.javaClass.simpleName}") }
        )
    }
    MatheuxCommand.SecurityToolsCatalog -> CommandOutcome(
        buildString {
            appendLine("أدوات الأمن السيبراني التعليمية المصرّحة (${SecurityTools.catalog().size}) — كلها حقيقية ومربوطة بي:")
            SecurityTools.catalog().forEachIndexed { index, tool ->
                appendLine("${index + 1}. ${tool.titleAr} (${tool.id})${if (tool.requiresAuthorization) " — يتطلب تصريحاً" else ""}")
                appendLine("   ماذا تنفّذ: ${tool.descriptionAr}")
                appendLine("   حدودها: ${tool.limitsAr}")
            }
            appendLine("جرّب: «افحص موقع https://example.com» أو «فك jwt <رمز>» أو أرفق HAR/ملفاً وسأحلّله بالأداة المناسبة.")
        },
        suggestions = listOf("افحص التطبيق", "استخرج API", "مساعدة")
    )
    MatheuxCommand.TranslateApp -> {
        val current = report ?: return CommandOutcome("اختر APK أولاً من تبويب فحص APK ثم قل: ترجم التطبيق")
        runCatching {
            val bundle = AppTranslator.extract(current.apkFile)
            val bundleFile = File(workDir, "translation-bundle.json")
            bundleFile.writeText(bundle.toJson(), Charsets.UTF_8)
            CommandOutcome(
                AppTranslator.renderChecklist(bundle) +
                    "\n\nحزمة الترجمة الكاملة محفوظة في ${bundleFile.absolutePath} (${bundle.dictionary().size} نصاً قابلاً للترجمة)." +
                    "\nملاحظة التوقيع: أي تعديل يُبطل التوقيع الأصلي؛ إعادة التوقيع تكون بمفتاحك المصرّح عبر ApkEditor، والحفاظ على نفس توقيع المطوّر الأصلي مستحيل دون مفتاحه الخاص.",
                suggestions = listOf("مساعدة", "ملخص التقرير")
            )
        }.getOrElse { CommandOutcome("تعذّر استخراج نصوص الترجمة: ${it.message}") }
    }
    is MatheuxCommand.InjectHook -> {
        val engine = frida ?: return CommandOutcome("محرك Frida غير متاح في هذه الشاشة.")
        runCatching {
            val script = engine.generateHookScript(command.className, command.methodName)
            val ready = engine.ensureGadgetReady().getOrThrow()
            var outcome = "تم توليد Hook لـ ${command.className}.${command.methodName} وتجهيز Gadget (${ready.state}). جارٍ التشغيل داخل Matheus؛ لحقن تطبيق آخر يلزم Root وServer أو Gadget في نسخة تملكها.\n\n$script"
            engine.startLocalGadgetAsync("agent-hook", script, onComplete = { })
            CommandOutcome(outcome, suggestions = listOf("حالة فريدا", "اشرح لي"))
        }.getOrElse { CommandOutcome("تعذّر تنفيذ الحقن: ${it.message}") }
    }
    else -> {
        val current = report ?: return CommandOutcome(
            "لا يوجد APK محلَّل بعد. افتح تبويب «فحص APK» واختر تطبيقاً، أو جرّب: افحص موقع https://example.com أو فك base64 …",
            suggestions = listOf("مساعدة", "حالة فريدا")
        )
        when (command) {
            MatheuxCommand.ApkSummary -> CommandOutcome(
                buildString {
                    appendLine("التطبيق: ${current.name}")
                    appendLine("الحزمة: ${current.packageName} • الإصدار: ${current.version}")
                    appendLine("minSdk ${current.minSdk} • targetSdk ${current.targetSdk} • الحجم ${current.bytes / 1024} KB")
                    appendLine("SHA-256: ${current.sha256}")
                    appendLine("DEX: ${current.dex.size} • مكتبات أصلية: ${current.nativeLibs.size} • صلاحيات: ${current.permissions.size}")
                    current.api?.let { appendLine("واجهات API: ${it.endpoints.size} • مضيفون: ${it.hosts.size}") }
                    current.secrets?.let { appendLine("مرشحات أسرار: ${it.candidates.size}") }
                    current.crypto?.let { appendLine("مؤشرات تشفير: ${it.findings.size}") }
                },
                suggestions = listOf("استخرج API", "ابحث عن الأسرار", "ملخص التقرير")
            )
            MatheuxCommand.ApiScan -> ApiDiscovery().analyze(current.apkFile).fold(
                { api -> CommandOutcome(
                    buildString {
                        appendLine("استخراج API من ${current.name}: ${api.endpoints.size} نقطة، ${api.hosts.size} مضيفاً${if (api.truncated) " (مقتطع عند الحد)" else ""}")
                        api.endpoints.forEach { appendLine("• ${it.value} [${it.confidence}]") }
                        if (api.hosts.isNotEmpty()) appendLine("المضيفون: ${api.hosts.joinToString()}")
                    },
                    api.evidence.map { it.id }, listOf("ابحث عن الأسرار", "الأدلة")
                ) },
                { CommandOutcome("فشل فحص API: ${it.message}") }
            )
            MatheuxCommand.SecretScan -> SecretDiscovery().analyze(current.apkFile).fold(
                { secrets -> CommandOutcome(
                    buildString {
                        appendLine("فحص الأسرار: ${secrets.candidates.size} مرشحاً في ${secrets.scannedFiles} ملفاً — القيم كاملة كما وُجدت:")
                        secrets.candidates.forEach { appendLine(formatSecretFull(it.label, it.provider, it.classification.name, it.confidence.name, it.source, it.line, it.rawValue)) }
                    },
                    suggestions = listOf("استخرج API", "ملخص التقرير")
                ) },
                { CommandOutcome("فشل فحص الأسرار: ${it.message}") }
            )
            MatheuxCommand.CryptoScan -> CryptoLab().analyze(current.apkFile).fold(
                { crypto -> CommandOutcome(
                    buildString {
                        appendLine("مؤشرات التشفير في DEX: ${crypto.findings.size} (مراجع نصية، لا تثبت الاستخدام وقت التشغيل)")
                        crypto.findings.forEach { appendLine("• ${it.title} [${it.severity}/${it.confidence}]") }
                        crypto.warnings.forEach { appendLine("⚠ $it") }
                    },
                    crypto.evidence.map { it.id }, listOf("الأدلة", "حالة فريدا")
                ) },
                { CommandOutcome("فشل فحص التشفير: ${it.message}") }
            )
            MatheuxCommand.EvidenceList -> {
                val evidence = current.analysis.session.evidence
                CommandOutcome(
                    buildString {
                        appendLine("أدلة جلسة ${current.name}: ${evidence.size}")
                        evidence.groupBy { it.kind }.entries.sortedByDescending { it.value.size }.take(15)
                            .forEach { appendLine("• ${it.key}: ${it.value.size}") }
                        appendLine("ابحث بكلمة: ابحث عن login")
                    },
                    evidence.map { it.id }, listOf("ملخص التقرير", "استخرج API")
                )
            }
            MatheuxCommand.ReportSummary -> CommandOutcome(
                buildString {
                    appendLine("تقرير ${current.name} (${current.packageName})")
                    AnalysisPresentation.engines(current.analysis).forEach {
                        appendLine("• ${it.engine}: ${it.status} — ${it.message}")
                        it.warning?.let { warning -> appendLine("  ⚠ $warning") }
                    }
                    appendLine("نتائج: ${current.analysis.session.findings.size} • أدلة: ${current.analysis.session.evidence.size} • محفوظ: ${if (current.analysis.saved) "نعم" else "لا"}")
                },
                suggestions = listOf("الأدلة", "ابحث عن الأسرار")
            )
            is MatheuxCommand.EvidenceSearch -> {
                val matches = MatheuxEvidenceRetriever().find(current.analysis, command.query)
                CommandOutcome(
                    if (matches.isEmpty()) "لا أدلة مطابقة لـ«${command.query}» في الجلسة الحالية."
                    else buildString {
                        appendLine("أدلة مطابقة (${matches.size}):")
                        matches.forEach { appendLine("• ${it.title} • ${it.source} [${it.confidence}]\n  ${it.detail}") }
                    },
                    matches.map { it.evidenceId }, listOf("الأدلة", "ملخص التقرير")
                )
            }
            MatheuxCommand.SignApk -> {
                val key = ApkEditor.ensureSigningKey(File(workDir, "matheus-signing.p12"), "matheus-local".toCharArray()).getOrElse { return CommandOutcome("تعذّر تجهيز مفتاح التوقيع: ${it.message}") }
                val out = File(workDir, current.name.substringBeforeLast('.') + "-signed.apk")
                ApkEditor.signV1(current.apkFile, out, key).fold(
                    { CommandOutcome("تم بناء وتوقيع APK (v1) وحفظه في ${out.absolutePath} بحجم ${out.length() / 1024} KB. ملاحظة: Android 11+ قد يشترط توقيع v2 لتثبيت targetSdk 30+.", suggestions = listOf("ملخص التقرير")) },
                    { CommandOutcome("فشل التوقيع: ${it.message}") }
                )
            }
            is MatheuxCommand.ReplaceText -> {
                val key = ApkEditor.ensureSigningKey(File(workDir, "matheus-signing.p12"), "matheus-local".toCharArray()).getOrElse { return CommandOutcome("تعذّر تجهيز مفتاح التوقيع: ${it.message}") }
                val out = File(workDir, current.name.substringBeforeLast('.') + "-modified.apk")
                ApkEditor.applyEdits(current.apkFile, out, listOf(ApkEditor.ApkEdit.ReplaceTextAll(command.from, command.to)), key).fold(
                    { CommandOutcome("تم استبدال «${command.from}» بـ«${command.to}» وإعادة بناء وتوقيع APK في ${out.absolutePath}.", suggestions = listOf("ملخص التقرير")) },
                    { CommandOutcome("فشل التعديل: ${it.message}") }
                )
            }
            MatheuxCommand.DecryptApk -> FileDecryptor.analyzeFile(current.apkFile).fold(
                { CommandOutcome(it.render(), suggestions = listOf("اشرح لي", "ابحث عن الأسرار")) },
                { CommandOutcome("فشل تحليل التشفير: ${it.message}") }
            )
            is MatheuxCommand.ExplainFunctions -> {
                runCatching {
                    val dexNames = current.dex.ifEmpty { listOf("classes.dex") }
                    val explanations = mutableListOf<String>()
                    ZipFile(current.apkFile).use { zip ->
                        for (name in dexNames.take(3)) {
                            val entry = zip.getEntry(name) ?: continue
                            val bytes = zip.getInputStream(entry).use { it.readBytes() }
                            val index = DexExplorer.analyze(name, bytes).getOrThrow()
                            val classes = index.classes.filter { command.classQuery.isBlank() || it.descriptor.contains(command.classQuery, true) }.take(5)
                            classes.forEach { cls -> explanations += FunctionExplainer.explainClass(cls).render() }
                            if (explanations.isNotEmpty()) break
                        }
                    }
                    if (explanations.isEmpty()) CommandOutcome("لم أجد كلاسات مطابقة لـ«${command.classQuery}» في DEX.")
                    else CommandOutcome(explanations.joinToString("\n\n"), suggestions = listOf("اشرح لي", "الأدلة"))
                }.getOrElse { CommandOutcome("تعذّر شرح الدوال: ${it.message}") }
            }
            else -> CommandOutcome(MatheuxCommandParser.helpText)
        }
    }
}


/**
 * Executes a clarified + authorized agent intent with the app's real tools.
 * Injection into another app still requires a verified backend (root server
 * or Gadget in an owned build); when that is absent the script is generated,
 * the local isolated Gadget path is used for Matheus itself, and the exact
 * blocker is reported instead of a fabricated success.
 */
private fun executeAuthorizedIntent(
    intent: IntentState,
    report: ApkReport?,
    frida: FridaEngine?,
    context: android.content.Context,
    attachments: List<StoredAttachment>
): CommandOutcome {
    val goal = intent.goal ?: "مراقبة"
    val steps = StringBuilder()
    steps.appendLine("تنفيذ مصرّح: $goal${intent.targetApp?.let { " في $it" } ?: ""}")
    intent.steps.forEachIndexed { index, step -> steps.appendLine("${index + 1}. $step") }
    val screenshotTerms = attachments.flatMap {
        AttachmentContext.searchTermsFromScreenshotText(it.ocrText.ifBlank { it.extractedText })
    }.distinct()
    if (screenshotTerms.isNotEmpty()) {
        steps.appendLine("كلمات من اللقطة المرفقة: ${screenshotTerms.joinToString()}")
    }
    val engine = frida ?: return CommandOutcome(
        steps.toString() + "\nمحرك Frida غير متاح في هذه الشاشة؛ لم يُنفَّذ حقن.",
        suggestions = listOf("حالة فريدا")
    )
    val status = engine.inspect()
    steps.appendLine("حالة Backend: ${status.state} — ${status.message}")
    val hooks = report?.let { current ->
        val query = (screenshotTerms + listOf(goal)).joinToString(" ")
        MatheuxPlanner().plan(current.analysis, query).hooks
    }.orEmpty()
    val script = when {
        hooks.isNotEmpty() -> engine.generateHookScript(
            hooks.first().className.substringAfterLast('.').ifBlank { hooks.first().className },
            Regex("->([A-Za-z_$][A-Za-z0-9_$]*)").find(hooks.first().methodSignature)?.groupValues?.getOrNull(1) ?: "onCreate"
        )
        goal.contains("شبكة") || goal.contains("network", true) -> engine.networkTraceScript()
        goal.contains("تشفير") || goal.contains("crypto", true) -> engine.cryptoTraceScript()
        else -> "Matheus.emit('agent', 'Authorized Matheux session started for goal: " +
            goal.replace("'", "") + "');"
    }
    if (hooks.isNotEmpty()) {
        steps.appendLine("Hook من دليل DEX حقيقي: ${hooks.first().methodSignature} [${hooks.first().confidence}]")
    }
    // Real execution in the isolated Gadget process; completion is reported
    // by notification/banner when the native result arrives.
    engine.startLocalGadgetAsync(
        "matheux-agent", script,
        onComplete = { result ->
            AssistantNotifications.notifyAssistantMessage(
                context, "Matheux — نتيجة الحقن",
                result.fold({ it.message }, { "فشل تشغيل Gadget المعزول: ${it.message}" })
            )
        }
    )
    steps.appendLine("بدأ التشغيل في عملية Gadget المعزولة :gadget؛ ستصلك النتيجة الحقيقية هنا، وبإشعار إن كنت خارج المحادثة، وتظهر الأحداث في شاشة Frida.")
    if (report != null && intent.targetApp != null &&
        !intent.targetApp.contains(report.packageName) && !intent.targetApp.contains(report.name)
    ) {
        steps.appendLine("تنبيه نطاق: الهدف المذكور (${intent.targetApp}) ليس APK المحلَّل حالياً (${report.name})؛ حقن تطبيق آخر يتطلب Root وfrida-server متحققاً أو نسخة Gadget تملكها، ولم أدّعِ حقنه.")
    }
    steps.appendLine("\nالسكربت المنفَّذ:\n$script")
    return CommandOutcome(steps.toString(), suggestions = listOf("حالة فريدا", "الأدلة"))
}

@Composable
fun MatheuxDashboard(
    report: ApkReport?,
    frida: FridaEngine? = null,
    onOpenDex: (String) -> Unit = {},
    onNavigate: (AppScreen) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val vault = remember(context) { ApiKeyVault(context) }
    val settings = remember(context) { MatheuxSettingsStore(context) }
    val repository = remember(context) { MatheuxConversationRepository(context) }
    val taskRepository = remember(context) { MatheuxTaskRepository(context) }
    val planner = remember { MatheuxPlanner() }
    var conversations by remember { mutableStateOf<List<MatheuxConversation>>(emptyList()) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // Aram can talk while Matheux writes: messages queue and are
    // answered in order right after the current reply, never lost.
    var queuedSends by remember { mutableStateOf<List<String>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(listOf("مساعدة", "افحص التطبيق", "استخرج API", "حالة فريدا")) }
    // المزود يُختار من الإعدادات فقط؛ المحادثة تستخدم المحفوظ وتحدّثه عند كل دخول.
    var provider by remember { mutableStateOf(settings.provider()) }
    LaunchedEffect(Unit) { provider = settings.provider() }
    var showConversations by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val memoryStore = remember(context) { UserMemoryStore(context) }
    val attachmentStore = remember(context) { AttachmentStore(context) }
    var pendingAttachments by remember { mutableStateOf<List<StoredAttachment>>(emptyList()) }
    // Swipe-to-reply: the message being quoted above the composer, if any.
    var replyTo by remember { mutableStateOf<MatheuxMessage?>(null) }
    var pendingIntent by remember { mutableStateOf<IntentState?>(null) }
    // Item 4: no in-chat banner at all; AssistantPresence suppresses
    // banner/overlay/heads-up while this conversation is on screen.
    var navSuggestion by remember { mutableStateOf<Pair<AppScreen, String>?>(null) }
    var pinnedTaskText by remember { mutableStateOf<String?>(null) }
    var pinnedTaskStatus by remember { mutableStateOf("") }
    var pendingScope by remember { mutableStateOf<PendingScopeConfirmation?>(null) }
    // Self-repair: a prepared GitHub code-fix proposal awaiting Aram's confirm.
    var pendingRepairConfirm by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var recordingVoice by remember { mutableStateOf(false) }
    val voiceRecorder = remember(context) {
        com.matheus.app.ui.VoiceRecorder(context)
    }
    var ttsEnabled by remember { mutableStateOf(false) }
    val speaker = remember(context) { AgentSpeaker(context) }
    val sendHolder = remember { arrayOf<(String) -> Unit>({}) }
    val toggleVoiceHolder = remember { arrayOf<() -> Unit>({}) }
    val voiceInput = remember(context) {
        VoiceInputController(
            context = context,
            onPartial = { partial -> if (partial.isNotBlank()) query = partial },
            onFinal = { finalText ->
                query = finalText
                ttsEnabled = true
                status = "سمعتك: «$finalText» — أرسلها الآن، وسيُقرأ الرد صوتياً"
                sendHolder[0](finalText)
            },
            onError = { message -> status = message },
            onListeningChanged = { value -> listening = value }
        )
    }
    DisposableEffect(context) {
        onDispose {
            voiceInput.destroy()
            speaker.shutdown()
        }
    }
    val audioPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) toggleVoiceHolder[0]()
        else status = "لا إذن للميكروفون؛ اسمح لـ Matheus باستخدام الميكروفون من إعدادات التطبيق لتفعيل المحادثة الصوتية."
    }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result reflected in system settings; chat works either way */ }
    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                status = "جارٍ قراءة المرفقات (OCR للصور)…"
                val imported = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri -> runCatching { attachmentStore.import(uri) }.getOrNull() }
                }
                pendingAttachments = pendingAttachments + imported
                status = if (imported.isEmpty()) "تعذّر قراءة المرفقات المختارة"
                else "أُرفق ${imported.size} ملفاً؛ اكتب طلبك ثم أرسل"
            }
        }
    }
    LaunchedEffect(Unit) {
        MatheusBackgroundService.start(context)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(report?.projectId, report?.analysis?.session?.id) {
        runCatching {
            val project = report?.projectId; val session = report?.analysis?.session?.id
            val (loaded, selected) = withContext(Dispatchers.IO) {
                val all = repository.list()
                val existing = all.firstOrNull { it.projectId == project && it.sessionId == session }
                val chosen = existing ?: repository.new(project, session)
                repository.list() to chosen
            }
            conversations = loaded; activeId = selected.id
        }.onFailure { status = "تعذّر فتح المحادثة: ${it.message}" }
    }
    val active = conversations.firstOrNull { it.id == activeId }
    val messages = active?.messages.orEmpty()
    val messagesById = remember(messages) { messages.associateBy { it.id } }
    // Item 7: a pinned ordered task survives reopening the conversation.
    LaunchedEffect(activeId) {
        replyTo = null
        val conversationId = activeId ?: return@LaunchedEffect
        val restored = withContext(Dispatchers.IO) {
            runCatching { taskRepository.pinned(conversationId).firstOrNull() }.getOrNull()
        }
        val pinnedMessage = conversations.firstOrNull { it.id == conversationId }
            ?.messages?.firstOrNull { it.pinned }
        if (restored != null) {
            pinnedTaskText = restored.query
            pinnedTaskStatus = when (restored.status) {
                "running" -> "قيد التنفيذ"
                "succeeded" -> "اكتملت"
                "failed" -> "فشلت"
                "cancelled" -> "أُلغيت"
                else -> restored.status
            }
        } else if (pinnedMessage != null) {
            pinnedTaskText = pinnedMessage.text
            pinnedTaskStatus = "مثبّتة"
        } else if (!busy) {
            pinnedTaskText = null
            pinnedTaskStatus = ""
        }
    }
    // Reading-position preservation (same logic as the workshop):
    // arrivals while Aram reads above never drag him down; a badge
    // counts new messages and jumps to the bottom on tap.
    var chatScroll by remember {
        mutableStateOf(com.matheus.app.ui.ChatScrollLogic.initial(0))
    }
    var lastChatCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            listState.firstVisibleItemIndex to
                (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                    ?: listState.firstVisibleItemIndex)
        }.collect { (first, lastVisible) ->
            chatScroll = com.matheus.app.ui.ChatScrollLogic.onScroll(
                chatScroll, first, messages.size, lastVisible
            )
        }
    }
    LaunchedEffect(messages.size, busy) {
        val total = messages.size + if (busy) 1 else 0
        val sentByUser = messages.lastOrNull()?.role == "user" &&
            messages.size > lastChatCount
        val decision = com.matheus.app.ui.ChatScrollLogic.onMessagesArrived(
            chatScroll.copy(totalCount = lastChatCount), total, sentByUser
        )
        chatScroll = decision.state
        lastChatCount = total
        if (decision.action == com.matheus.app.ui.ScrollAction.SCROLL_TO_BOTTOM &&
            decision.targetIndex != null && total > 0
        ) {
            runCatching { listState.animateScrollToItem(decision.targetIndex) }
        }
    }

    fun send(
        rawText: String,
        voiceFile: java.io.File? = null,
        voiceDurationSec: Int = 0,
        voicePeaks: List<Int> = emptyList()
    ) {
        val attachments = pendingAttachments
        val text = rawText.trim().ifBlank {
            if (attachments.isNotEmpty()) "حلّل المرفق المرسل" else ""
        }
        if (text.isEmpty()) return
        if (busy) {
            queuedSends = queuedSends + text
            if (rawText.trim() == query.trim()) query = ""
            status = "وصلت رسالتك؛ سأرد عليها فور انتهاء الرد الحالي دون إيقافه"
            return
        }
        val conversation = active ?: runCatching { repository.new(report?.projectId, report?.analysis?.session?.id) }.getOrNull()
        if (conversation == null) { status = "تعذّر إنشاء محادثة"; return }
        // Consume the quoted reply only once the send actually goes out,
        // so a blocked/empty send keeps the quote bar in place.
        val replyTarget = replyTo
        val replyContext = replyTarget?.let {
            "\n\n[هذا رد على رسالة ${replyAuthorLabel(it)} السابقة: «${it.text.take(500)}»]"
        }.orEmpty()
        query = ""; pendingAttachments = emptyList(); replyTo = null; busy = true; status = ""
        navSuggestion = null
        playSendSound()
        MatheusBackgroundService.start(context)
        // Routing decided up front so an execution order can pin its task
        // message before any work starts (item 7).
        val parsedCommand = MatheuxCommandParser.parse(text)
        val internetIntent = resolveInternetIntent(text)
        val repairRequest = SelfRepairIntent.parse(text)
        val confirmingAuthorization = (pendingIntent?.stage == IntentStage.READY_FOR_AUTHORIZATION &&
            Regex("(?i)^(نعم|اي|أي|مصرح|مصرّح|مسموح|نفذ|نفّذ|تابع|yes|authorized|go)\\b")
                .containsMatchIn(text.trim())) ||
            (pendingScope != null && InternetScopeNeed.isConfirmation(text))
        val pinTask = repairRequest != null || TaskIntentDetector.isTaskOrder(
            text,
            hasExecutableCommand = isExecutableCommand(parsedCommand),
            hasInternetIntent = internetIntent != null,
            confirmingAuthorization = confirmingAuthorization
        )
        scope.launch {
            var task = runCatching { taskRepository.update(taskRepository.create(conversation.id, text), "running") }.getOrNull()
            if (pinTask) {
                task = task?.let { runCatching { taskRepository.pin(it) }.getOrDefault(it) }
                pinnedTaskText = text
                pinnedTaskStatus = "جارٍ التنفيذ"
            }
            try {
                val userMessage = MatheuxMessage(
                    role = "user", text = text,
                    attachments = attachments.map { it.name },
                    replyToId = replyTarget?.id,
                    pinned = pinTask,
                    // Voice note: bubble shows the player only; text is
                    // the hidden transcript used to understand the order.
                    voiceAudioPath = voiceFile?.absolutePath,
                    voiceDurationSec = voiceDurationSec,
                    voicePeaks = voicePeaks
                )
                val withUser = conversation.copy(
                    title = if (conversation.messages.isEmpty()) text.take(60) else conversation.title,
                    messages = conversation.messages + userMessage,
                    updatedAt = System.currentTimeMillis()
                )
                conversations = withContext(Dispatchers.IO) { repository.save(withUser); repository.list() }
                activeId = conversation.id
                withContext(Dispatchers.IO) { runCatching { memoryStore.learnFrom(text) } }

                val attachmentContext = attachments.joinToString("\n\n") { it.contextForAssistant() }
                val knownApps = listOfNotNull(report?.name, report?.packageName)
                val outcome: CommandOutcome
                val role: String
                val parsed = parsedCommand
                suspend fun runInternet(intent: InternetIntent, scope: InternetScope): CommandOutcome {
                    val currentProvider = settings.provider()
                    if (intent is InternetIntent.Task &&
                        !vault.has(currentProvider, settings.keyId(currentProvider))
                    ) {
                        return CommandOutcome(
                            "مهمة الإنترنت متعددة الخطوات تحتاج مفتاح مزود ${currentProvider.title} المحفوظ في الإعدادات ليخطط الوكيل وينفّذ بالأدوات. " +
                                "الأوامر المباشرة تعمل دون مفتاح: «ابحث في الإنترنت عن …» أو «افتح https://…» أو «نزّل https://…».",
                            suggestions = listOf("مساعدة"),
                            navScreen = AppScreen.SETTINGS, navLabel = "فتح الإعدادات لحفظ المفتاح"
                        )
                    }
                    val result = withContext(Dispatchers.IO) {
                        buildInternetRunner(context, vault, settings, scope)
                            .runIntent(intent, AppCatalog.contextForAgent(text) + replyContext) { step ->
                                status = "خطوة ${step.index}: ${step.tool} — ${step.summary.take(90)}"
                            }
                    }
                    return CommandOutcome(
                        result.render(),
                        suggestions = listOf("اشرح لي", "مساعدة")
                    )
                }
                when {
                    // Authorized-scope confirmation for a waiting internet order.
                    pendingScope != null && InternetScopeNeed.isCancellation(text) -> {
                        val host = pendingScope!!.host
                        pendingScope = null
                        outcome = CommandOutcome("أُلغي الفحص النشط على $host؛ لم يُنفَّذ شيء. القراءة والبحث العامان ما زالا متاحين دون تأكيد.")
                        role = "assistant"
                    }
                    pendingScope != null && InternetScopeNeed.isConfirmation(text) -> {
                        val pending = pendingScope!!
                        pendingScope = null
                        outcome = runInternet(pending.intent, InternetScope.confirmed(pending.host))
                        role = "tool"
                    }
                    // Deterministic developer identity, any phrasing.
                    DeveloperIdentity.isDeveloperQuestion(text) -> {
                        outcome = CommandOutcome(DeveloperIdentity.answer())
                        role = "assistant"
                    }
                    parsed == MatheuxCommand.ShowMemory -> {
                        val facts = withContext(Dispatchers.IO) { memoryStore.facts() }
                        outcome = CommandOutcome(
                            if (facts.isEmpty()) "لا ذاكرة محفوظة بعد. أتعلم تفضيلاتك الصريحة فقط (دون أسرار) وأستخدمها لتخصيص الأسلوب."
                            else buildString {
                                appendLine("ذاكرتي المحلية عنك (${facts.size}):")
                                facts.forEach { appendLine("- ${it.kind}: ${it.value}") }
                                appendLine("قل «امسح الذاكرة» لحذفها كلها.")
                            }
                        )
                        role = "assistant"
                    }
                    parsed == MatheuxCommand.ClearMemory -> {
                        withContext(Dispatchers.IO) { memoryStore.clear() }
                        outcome = CommandOutcome("تم مسح ذاكرة التفضيلات المحلية بالكامل.")
                        role = "assistant"
                    }
                    // Self-repair: diagnose real app state, run safe fixes,
                    // and (for code bugs) prepare a GitHub branch/PR proposal
                    // that only executes after Aram confirms + PermissionGate.
                    repairRequest != null -> {
                        val repair = withContext(Dispatchers.IO) {
                            runCatching {
                                SelfRepairEngine(context).handle(repairRequest) { step -> status = step }
                            }.getOrElse { error ->
                                SelfRepairEngine.RepairOutcome(
                                    "تعذّر مسار الإصلاح الذاتي: ${error.message ?: error.javaClass.simpleName}. لم أغيّر شيئاً."
                                )
                            }
                        }
                        pendingRepairConfirm = repair.awaitingGitHubConfirm
                        outcome = CommandOutcome(
                            repair.text,
                            suggestions = repair.suggestions,
                            navScreen = if (repair.navToSettings) AppScreen.SETTINGS else null,
                            navLabel = if (repair.navToSettings) "فتح الإعدادات" else null
                        )
                        role = "tool"
                    }
                    // Item 10: an order to the workshop executes there
                    // for real (leader distributes, agents work, result
                    // + evidence return here) — never mere analysis or
                    // catalogue tokens.
                    WorkshopBridgeIntent.detect(text) != null -> {
                        val bridge = withContext(Dispatchers.IO) {
                            WorkshopBridge.execute(context, vault, settings, text) { step ->
                                status = step
                            }
                        }
                        outcome = CommandOutcome(
                            bridge.textAr,
                            suggestions = listOf("مساعدة"),
                            navScreen = AppScreen.WORKSHOP,
                            navLabel = "فتح الورشة / النتيجة"
                        )
                        role = "tool"
                    }
                    // Item 8: where/how questions answered from the app catalogue,
                    // with a navigation button to the exact screen.
                    CatalogQuestionDetector.isCatalogQuestion(text) -> {
                        val catalogQuery = CatalogQuestionDetector.query(text)
                        val hits = AppCatalog.search(catalogQuery, 3)
                        outcome = if (hits.isEmpty()) {
                            CommandOutcome(
                                "لم أجد في كتالوج التطبيق ما يطابق «$catalogQuery». الشاشات: الرئيسية (أقسام Frida وWeb/API وفحص APK والأدوات العشر)، Matheux، ورشة الوكلاء، الإعدادات (مفاتيح المزودين).",
                                suggestions = listOf("مساعدة", "أدوات الأمن"),
                                navScreen = AppScreen.HOME, navLabel = "فتح الرئيسية"
                            )
                        } else {
                            val first = hits.first()
                            CommandOutcome(
                                AppCatalog.whereIs(catalogQuery) ?: first.howTo,
                                suggestions = listOf("مساعدة"),
                                navScreen = AppScreen.fromCatalog(first.id, first.tabIndex),
                                navLabel = "افتح: ${first.titleAr}"
                            )
                        }
                        role = "assistant"
                    }
                    // Item 1: internet orders run through the real agent loop
                    // (steps + sources) before any provider discussion.
                    internetIntent != null -> {
                        val scopeHost = InternetScopeNeed.hostNeedingConfirmation(text)
                        if (scopeHost != null && !InternetScopeNeed.alreadyConfirmedIn(text)) {
                            pendingScope = PendingScopeConfirmation(internetIntent, scopeHost, text)
                            outcome = CommandOutcome(
                                "هذا فحص نشط أعمق على $scopeHost، ويعمل فقط على نطاق مصرّح. أكّد صراحة أن $scopeHost لك أو مصرّح لك باختباره بكتابة «مصرّح، نفّذ» وسأعيد التشغيل بالنطاق المؤكد، أو اكتب «إلغاء».",
                                suggestions = listOf("مصرّح، نفّذ", "إلغاء")
                            )
                            role = "assistant"
                        } else {
                            outcome = runInternet(
                                internetIntent,
                                if (scopeHost != null) InternetScope.confirmed(scopeHost) else InternetScope()
                            )
                            role = "tool"
                        }
                    }
                    // Agent intent flow: clarify -> authorize -> execute.
                    else -> {
                        val confirmingAuthorization = pendingIntent?.stage == IntentStage.READY_FOR_AUTHORIZATION &&
                            Regex("(?i)^(نعم|اي|أي|مصرح|مصرّح|مسموح|نفذ|نفّذ|تابع|yes|authorized|go)\\b")
                                .containsMatchIn(text.trim())
                        val plan = AgentIntentPlanner.plan(text, knownApps, pendingIntent)
                        when {
                            confirmingAuthorization -> {
                                val intent = pendingIntent!!
                                pendingIntent = null
                                outcome = withContext(Dispatchers.IO) {
                                    executeAuthorizedIntent(intent, report, frida, context, attachments)
                                }
                                role = "tool"
                            }
                            plan.needsClarification -> {
                                pendingIntent = plan
                                outcome = CommandOutcome(
                                    plan.clarificationQuestion ?: "ما الذي تريده بالضبط؟",
                                    suggestions = listOf("مراقبة الدوال", "تتبع الشبكة", "فحص التشفير", "تسجيل الدخول")
                                )
                                role = "assistant"
                            }
                            plan.stage == IntentStage.READY_FOR_AUTHORIZATION -> {
                                pendingIntent = plan
                                outcome = CommandOutcome(
                                    buildString {
                                        appendLine("فهمت الهدف: ${plan.goal ?: text}${plan.targetApp?.let { " في $it" } ?: ""}.")
                                        appendLine("خطواتي:")
                                        plan.steps.forEachIndexed { index, step -> appendLine("${index + 1}. $step") }
                                        appendLine("أكّد أن هذا التطبيق/الموقع ضمن نطاق اختبار مصرّح به بكتابة «مصرّح، نفّذ» وسأنفّذ بنفسي دون تدخل إضافي.")
                                    },
                                    suggestions = listOf("مصرّح، نفّذ")
                                )
                                role = "assistant"
                            }
                            parsed != null && parsed != MatheuxCommand.ExplainLast -> {
                                outcome = withContext(Dispatchers.IO) {
                                    runCatching { executeCommand(parsed, report, frida, context.filesDir) }
                                        .getOrElse { CommandOutcome("فشل تنفيذ الأمر: ${it.message ?: it.javaClass.simpleName}") }
                                }
                                role = "tool"
                            }
                            attachments.isNotEmpty() && report != null &&
                                Regex("ابحث|مكان|صورة|لقطة|search|where").containsMatchIn(text) -> {
                                // Screenshot -> OCR keywords -> evidence search in the lab app.
                                val terms = attachments.flatMap { attachment ->
                                    AttachmentContext.searchTermsFromScreenshotText(
                                        attachment.ocrText.ifBlank { attachment.extractedText }
                                    )
                                }.distinct()
                                val matches = terms.flatMap { term ->
                                    MatheuxEvidenceRetriever().find(report.analysis, term)
                                }.distinctBy { it.evidenceId }
                                outcome = CommandOutcome(
                                    buildString {
                                        appendLine(attachmentContext)
                                        appendLine()
                                        if (terms.isEmpty()) {
                                            appendLine("لم يستخرج OCR كلمات قابلة للبحث من الصورة؛ جرّب لقطة أوضح أو اكتب اسم الشاشة/الدالة.")
                                        } else {
                                            appendLine("كلمات مستخرجة من اللقطة: ${terms.joinToString()}")
                                            if (matches.isEmpty()) appendLine("لا أدلة مطابقة في تحليل ${report.name} الحالي لهذه الكلمات.")
                                            else {
                                                appendLine("أماكن مطابقة في الأدلة (${matches.size}):")
                                                matches.forEach { appendLine("• ${it.title} • ${it.source} [${it.confidence}]\n  ${it.detail}") }
                                                appendLine("قل «احقن هذا المكان» وسأسألك عن الهدف ثم أنفّذ ضمن نطاق مصرّح.")
                                            }
                                        }
                                    },
                                    matches.map { it.evidenceId },
                                    listOf("احقن هذا المكان", "الأدلة")
                                )
                                role = "tool"
                            }
                            else -> {
                                val explainLast = if (parsed == MatheuxCommand.ExplainLast)
                                    conversation.messages.lastOrNull { it.role == "tool" || it.role == "assistant" }?.text else null
                                val model = settings.model(provider); val keyId = settings.keyId(provider)
                                if (!vault.has(provider, keyId)) {
                                    outcome = CommandOutcome(
                                        "لا يوجد مفتاح محفوظ لمزود ${provider.title}. احفظه مرة واحدة من تبويب الإعدادات وسيبقى محفوظاً، أو استخدم أوامري المحلية (اكتب: مساعدة)." +
                                            if (attachmentContext.isNotBlank()) "\n\n$attachmentContext" else "",
                                        suggestions = listOf("مساعدة", "أدوات الأمن", "افحص التطبيق"),
                                        navScreen = AppScreen.SETTINGS, navLabel = "فتح الإعدادات لحفظ المفتاح"
                                    )
                                    role = "assistant"
                                } else {
                                    val evidencePlan = report?.let { planner.plan(it.analysis, explainLast ?: text) }
                                    // Long session memory: full recent history, never clipped per message.
                                    val history = conversation.messages.takeLast(24).joinToString("\n") {
                                        (if (it.role == "user") "المستخدم" else if (it.role == "tool") "نتيجة أداة" else "Matheux") + ": " + it.text
                                    }
                                    val ask = buildString {
                                        append(if (explainLast != null)
                                            "اشرح لي آخر نتيجة التالية وناقشها: ماذا تعني، وما أهميتها، وما الخطوة التالية؟\n$explainLast"
                                        else text)
                                        append(replyContext)
                                        if (attachmentContext.isNotBlank()) {
                                            appendLine()
                                            appendLine()
                                            appendLine(attachmentContext)
                                        }
                                    }
                                    val memorySummary = withContext(Dispatchers.IO) {
                                        runCatching { memoryStore.relevantSummary(text) }.getOrDefault("")
                                    }
                                    val contextText = buildString {
                                        // Item 8: the agent knows the whole app catalogue.
                                        appendLine(AppCatalog.contextForAgent(text))
                                        appendLine()
                                        if (history.isNotBlank()) appendLine("سجل المحادثة:\n$history\n")
                                        append(evidencePlan?.let { planner.userContext(it, ask) }
                                            ?: "طلب المستخدم: $ask\nلا توجد جلسة تحليل APK مفتوحة حالياً؛ ناقش واشرح دون اختراع نتائج فحص.")
                                    }
                                    val result = withContext(Dispatchers.IO) {
                                        settings.select(provider, model, keyId)
                                        AiProviderClient(vault).complete(
                                            ProviderConfig(provider, model, keyId),
                                            planner.systemPrompt(memorySummary), contextText
                                        ) { used -> if (used != model) settings.select(provider, used, keyId) }
                                    }
                                    val isFirstAssistant = conversation.messages.none { it.role == "assistant" }
                                    outcome = result.fold(
                                        { reply ->
                                            CommandOutcome(
                                                AssistantTextCleaner.clean(reply, isFirstAssistant),
                                                evidencePlan?.evidence?.map { it.evidenceId }.orEmpty(),
                                                listOf("الأدلة", "ملخص التقرير")
                                            )
                                        },
                                        { error -> CommandOutcome(error.message ?: "تعذّر رد ${provider.title}؛ المفتاح ما زال محفوظاً.", suggestions = listOf("مساعدة")) }
                                    )
                                    role = "assistant"
                                }
                            }
                        }
                    }
                }
                val reaction = ReactionEngine.choose(text, assistantUnderstood = true)
                // Keep the pin while clarification / authorization / scope
                // confirmation is still pending; unpin on finish or cancel,
                // keeping the result message in the conversation.
                val keepPinned = pendingIntent != null || pendingScope != null || pendingRepairConfirm
                val finalConversation = withUser.copy(
                    messages = withUser.messages.map { message ->
                        if (message.id == userMessage.id) {
                            message.copy(
                                reaction = reaction ?: message.reaction,
                                pinned = if (keepPinned) message.pinned else false
                            )
                        } else message
                    } + MatheuxMessage(
                        role = role,
                        text = com.matheus.app.ai.workshop.ChatContextGuard
                            .stripAbsentTags(
                                outcome.text, setOf("gemini"),
                                com.matheus.app.ai.workshop.WorkshopAgents.all
                            ),
                        evidenceIds = outcome.evidenceIds
                    ),
                    updatedAt = System.currentTimeMillis()
                )
                conversations = withContext(Dispatchers.IO) { repository.save(finalConversation); repository.list() }
                activeId = conversation.id
                if (outcome.suggestions.isNotEmpty()) suggestions = outcome.suggestions
                navSuggestion = outcome.navScreen?.let { screen ->
                    screen to (outcome.navLabel ?: "افتح: ${screen.titleAr}")
                }
                if (ttsEnabled) speaker.speak(outcome.text)
                // Suppressed automatically while this chat is on screen;
                // outside it, phone notification + banner + overlay as usual.
                AssistantNotifications.notifyAssistantMessage(context, "Matheux", outcome.text)
                if (keepPinned && pinTask) {
                    pinnedTaskStatus = if (pendingScope != null) "بانتظار تأكيد النطاق المصرّح"
                        else "بانتظار التأكيد"
                    task?.let { runCatching { taskRepository.update(it, "awaiting_confirmation") } }
                } else {
                    task?.let {
                        runCatching {
                            val finished = taskRepository.finish(it, outcome.text)
                            taskRepository.pin(finished, pinned = false)
                        }
                    }
                    if (pinTask || confirmingAuthorization || InternetScopeNeed.isCancellation(text)) {
                        // Also release the original awaiting task record.
                        runCatching {
                            taskRepository.pinned(conversation.id)
                                .forEach { taskRepository.pin(it, pinned = false) }
                        }
                        pinnedTaskText = null
                        pinnedTaskStatus = ""
                    }
                }
            } catch (error: CancellationException) {
                task?.let {
                    runCatching {
                        val cancelled = taskRepository.update(it, "cancelled", "أُلغيت")
                        taskRepository.pin(cancelled, pinned = false)
                    }
                }
                if (pinTask) { pinnedTaskText = null; pinnedTaskStatus = "" }
                throw error
            } catch (error: Exception) {
                task?.let {
                    runCatching {
                        val failed = taskRepository.update(it, "failed", error.message)
                        taskRepository.pin(failed, pinned = false)
                    }
                }
                if (pinTask) { pinnedTaskText = null; pinnedTaskStatus = "" }
                status = "حدث خطأ دون إغلاق التطبيق: ${error.message ?: error.javaClass.simpleName}"
            } finally {
                busy = false
                val next = queuedSends.firstOrNull()
                if (next != null) {
                    queuedSends = queuedSends.drop(1)
                    send(next)
                }
            }
        }
    }

    sendHolder[0] = { spoken -> send(spoken) }
    fun toggleVoice() {
        // Batch 14 item 1: mic records a real voice-note file; tapping
        // again stops and sends it as a voice note (hidden transcript
        // via Aram's own Whisper key only routes the order).
        if (recordingVoice) {
            recordingVoice = false
            listening = false
            val result = voiceRecorder.stop()
            if (result == null) {
                status = "تعذّر تسجيل البصمة (قصيرة جداً؟)؛ جرّب مجدداً"
                return
            }
            status = "أُرسلت بصمتك الصوتية؛ أفهمها دون تحويلها لنص ظاهر"
            scope.launch {
                val transcript = withContext(Dispatchers.IO) {
                    com.matheus.app.ui.VoiceTranscriber.transcribe(
                        result.file,
                        vault.get(AiProvider.GROQ, settings.keyId(AiProvider.GROQ))
                            ?: vault.get(AiProvider.GROQ, "default"),
                        vault.get(AiProvider.OPENAI, settings.keyId(AiProvider.OPENAI))
                            ?: vault.get(AiProvider.OPENAI, "default")
                    )
                }
                if (transcript.isNullOrBlank()) {
                    status = "وصلت بصمتك وبقيت بصمة، لكن فهمها يحتاج مفتاح " +
                        "Groq أو OpenAI محفوظاً للتفريغ؛ أضفه من الإعدادات " +
                        "أو اكتب الأمر نصاً هذه المرة"
                    // Still show the voice note in chat honestly.
                    val conversation = active
                    if (conversation != null) {
                        val msg = MatheuxMessage(
                            role = "user", text = "",
                            voiceAudioPath = result.file.absolutePath,
                            voiceDurationSec = result.durationSec,
                            voicePeaks = result.peaks
                        )
                        val updated = conversation.copy(
                            messages = conversation.messages + msg,
                            updatedAt = System.currentTimeMillis()
                        )
                        conversations = withContext(Dispatchers.IO) {
                            repository.save(updated); repository.list()
                        }
                        activeId = conversation.id
                    }
                } else {
                    ttsEnabled = true
                    send(
                        transcript,
                        voiceFile = result.file,
                        voiceDurationSec = result.durationSec,
                        voicePeaks = result.peaks
                    )
                }
            }
            return
        }
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val started = voiceRecorder.start(
                java.util.UUID.randomUUID().toString()
            )
            if (started) {
                recordingVoice = true
                listening = true
                status = "🔴 جارٍ تسجيل بصمتك الصوتية… اضغط الميكروفون للإرسال"
            } else {
                status = "تعذّر بدء التسجيل؛ جرّب مجدداً"
            }
        } else {
            audioPermission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }

    toggleVoiceHolder[0] = { toggleVoice() }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(modifier.fillMaxSize().background(ChatBg)) {
        CrowBackground(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize()) {
            // ترويسة مثل واتساب
            Surface(color = ChatPanel.copy(alpha = 0.92f), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        Surface(color = ChatPanel, shape = CircleShape, modifier = Modifier.size(44.dp).border(1.5.dp, ChatGold, CircleShape)) {
                            val avatar = remember(context) { MatheuxAvatar.bitmap(context) }
                            if (avatar != null) {
                                Image(
                                    bitmap = avatar.asImageBitmap(),
                                    contentDescription = "Matheux",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape)
                                )
                            } else {
                                Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.SmartToy, null, tint = ChatGold) }
                            }
                        }
                        Box(Modifier.size(11.dp).align(Alignment.BottomEnd).background(ChatAccent, CircleShape).border(2.dp, ChatBg, CircleShape))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Matheux", color = ChatSilver, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            when {
                                busy -> "جاري الكتابة…"
                                report != null -> "متصل بتحليل ${report.name}"
                                else -> "متصل بأدوات Matheus"
                            },
                            color = ChatMuted, fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = {
                        ttsEnabled = !ttsEnabled
                        if (!ttsEnabled) speaker.stop()
                        status = if (ttsEnabled) "سيُقرأ رد الوكيل صوتياً" else "أُوقف الرد الصوتي"
                    }, modifier = Modifier.border(1.dp, ChatGoldSoft, CircleShape)) {
                        Icon(
                            if (ttsEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            if (ttsEnabled) "إيقاف الرد الصوتي" else "تشغيل الرد الصوتي",
                            tint = if (ttsEnabled) ChatAccent else ChatGold
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(onClick = {
                        runCatching { val created = repository.new(report?.projectId, report?.analysis?.session?.id); conversations = repository.list(); activeId = created.id }
                            .onFailure { status = it.message ?: "تعذّر إنشاء محادثة" }
                    }, modifier = Modifier.border(1.dp, ChatGoldSoft, CircleShape)) { Icon(Icons.Default.Edit, "محادثة جديدة", tint = ChatGold) }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { showConversations = !showConversations },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ChatGold),
                        border = androidx.compose.foundation.BorderStroke(1.dp, ChatGoldSoft)) { Text("المحادثات", fontSize = 12.sp) }
                }
            }
            // Item 7: pinned ordered task stays visible above the chat
            // with its progress until it finishes or is cancelled.
            pinnedTaskText?.let { pinnedText ->
                Surface(
                    color = Color(0xFF0B2E22), shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)
                        .border(1.dp, ChatGold, RoundedCornerShape(14.dp))
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PushPin, null, tint = ChatGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("مهمة مثبّتة • $pinnedTaskStatus", color = ChatGold,
                                fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            Text(pinnedText, color = ChatSilver, fontSize = 12.sp, maxLines = 2)
                        }
                        if (busy) CircularProgressIndicator(
                            Modifier.size(16.dp), color = ChatAccent, strokeWidth = 2.dp
                        )
                    }
                }
            }
            if (showConversations) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp).background(ChatPanel)) {
                    items(conversations.take(20), key = { it.id }) { conversation ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { activeId = conversation.id; showConversations = false }, modifier = Modifier.weight(1f)) {
                                Text("${conversation.title} • ${conversation.messages.size} رسالة", color = if (conversation.id == activeId) Color.White else ChatMuted, fontSize = 12.sp)
                            }
                            IconButton(onClick = {
                                runCatching { repository.delete(conversation.id); conversations = repository.list(); if (activeId == conversation.id) activeId = conversations.firstOrNull()?.id }
                            }) { Icon(Icons.Default.Delete, "حذف", tint = ChatMuted, modifier = Modifier.size(18.dp)) }
                        }
                    }
                }
            }
            // الرسائل
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                if (messages.isEmpty()) item {
                    Surface(color = BubbleTool, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "جرّب: «افحص التطبيق» أو «ابحث في الإنترنت عن …» أو «أين أجد Frida؟» أو أرفق صورة/ملفاً من أيقونة المشبك، أو تحدث من الميكروفون.",
                            color = ChatSilver, fontSize = 12.sp, modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                items(messages, key = { it.id }) { message ->
                    SwipeToReplyBox(
                        onReply = { replyTo = message },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ChatBubble(message, replyTarget = messagesById[message.replyToId])
                    }
                }
                if (busy) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        Surface(color = BubbleTheirs, shape = RoundedCornerShape(12.dp)) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                TypingDots()
                                Spacer(Modifier.width(8.dp))
                                Text("جاري الكتابة…", color = ChatMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            if (chatScroll.showNewMessagesBadge) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    Surface(
                        color = ChatGold, shape = RoundedCornerShape(50),
                        modifier = Modifier.clickable {
                            chatScroll = com.matheus.app.ui.ChatScrollLogic
                                .onJumpToBottomClicked(chatScroll).state
                            scope.launch {
                                val total = listState.layoutInfo.totalItemsCount
                                if (total > 0) runCatching {
                                    listState.animateScrollToItem(total - 1)
                                }
                            }
                        }
                    ) {
                        Text(
                            "⬇ " + com.matheus.app.ui.ChatScrollLogic
                                .newMessagesLabel(chatScroll.unseenCount),
                            color = Color(0xFF1B1405), fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            if (status.isNotBlank()) Text(status, color = Color(0xFFFFD08A), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp))
            navSuggestion?.let { (screen, label) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)) {
                    AssistChip(
                        onClick = { navSuggestion = null; onNavigate(screen) },
                        label = { Text("🧭 $label", fontSize = 11.sp) }
                    )
                }
            }
            // اقتراحات قابلة للضغط تنفّذ فعلاً
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.take(4).forEach { suggestion ->
                    AssistChip(onClick = { send(suggestion) }, enabled = !busy, label = { Text(suggestion, fontSize = 11.sp) })
                }
            }
            if (pendingAttachments.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pendingAttachments.forEach { attachment ->
                        AssistChip(
                            onClick = { pendingAttachments = pendingAttachments - attachment },
                            label = { Text("📎 ${attachment.name} ✕", fontSize = 11.sp) }
                        )
                    }
                }
            }
            // Quoted reply preview above the composer (swipe a bubble).
            replyTo?.let { target ->
                Surface(
                    color = ChatPanel,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                ) {
                    Row(
                        Modifier.padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.width(3.dp).height(30.dp)
                                .background(replyAuthorColor(target), RoundedCornerShape(2.dp))
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "رد على ${replyAuthorLabel(target)}",
                                color = replyAuthorColor(target),
                                fontSize = 11.sp, fontWeight = FontWeight.Bold
                            )
                            Text(
                                target.text, color = ChatMuted, fontSize = 11.5.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { replyTo = null }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.Close, "إلغاء الرد",
                                tint = ChatMuted, modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
            // شريط إدخال سفلي: مشبك إرفاق شامل + ميكروفون حقيقي، دون علامة +
            Row(
                Modifier.fillMaxWidth().background(ChatBg).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    IconButton(
                        onClick = { showAttachMenu = true },
                        modifier = Modifier.size(44.dp).border(1.dp, ChatGoldSoft, CircleShape)
                    ) {
                        Icon(Icons.Default.AttachFile, "إرفاق صورة أو ملف", tint = ChatGold)
                    }
                    DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("🖼 صور (تُقرأ OCR)") },
                            onClick = {
                                showAttachMenu = false
                                attachmentPicker.launch(arrayOf("image/*"))
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("📄 ملفات ومستندات") },
                            onClick = {
                                showAttachMenu = false
                                attachmentPicker.launch(arrayOf("application/*", "text/*"))
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("📎 أي نوع ملف") },
                            onClick = {
                                showAttachMenu = false
                                attachmentPicker.launch(arrayOf("*/*"))
                            }
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = {
                        Text(
                            if (listening) "أستمع… تحدث الآن" else "اكتب أمراً أو سؤالاً…",
                            color = if (listening) ChatAccent else ChatMuted
                        )
                    },
                    modifier = Modifier.weight(1f), maxLines = 4,
                    shape = RoundedCornerShape(26.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = ChatPanel, unfocusedContainerColor = ChatPanel,
                        focusedBorderColor = if (listening) ChatAccent else ChatGold,
                        unfocusedBorderColor = if (listening) ChatAccent else ChatGoldSoft,
                        focusedTextColor = ChatSilver, unfocusedTextColor = ChatSilver
                    )
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = { toggleVoice() },
                    modifier = Modifier.size(44.dp)
                        .background(if (listening) Color(0xFF7A1F1F) else ChatPanel, CircleShape)
                        .border(1.dp, if (listening) Color(0xFFFF8A8A) else ChatGoldSoft, CircleShape)
                ) {
                    Icon(
                        if (listening) Icons.Default.Stop else Icons.Default.Mic,
                        if (listening) "إيقاف الاستماع" else "تحدث صوتياً",
                        tint = if (listening) Color(0xFFFFB3B3) else ChatGold
                    )
                }
                Spacer(Modifier.width(8.dp))
                FloatingActionButton(
                    onClick = { send(query) },
                    containerColor = ChatAccent, contentColor = Color.White,
                    shape = CircleShape, modifier = Modifier.size(50.dp).border(1.5.dp, ChatGold, CircleShape)
                ) { Icon(Icons.AutoMirrored.Filled.Send, "إرسال") }
            }
        }
        }
    }
}

/** خلفية دوائر إلكترونية خفيفة مرسومة بـCanvas دون صور. */
@Composable
private fun CircuitBackground(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val line = ChatGold.copy(alpha = 0.07f)
        val node = ChatAccent.copy(alpha = 0.10f)
        val step = 92f
        var y = step
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) 30f else 76f
            while (x < size.width) {
                drawLine(line, Offset(x, y), Offset(x + 46f, y), strokeWidth = 1.4f)
                drawLine(line, Offset(x + 46f, y), Offset(x + 46f, y + 34f), strokeWidth = 1.4f)
                drawCircle(node, radius = 3.2f, center = Offset(x, y))
                drawCircle(line, radius = 5.5f, center = Offset(x + 46f, y + 34f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f))
                x += step * 1.7f
            }
            y += step; row++
        }
    }
}

private fun replyAuthorLabel(message: MatheuxMessage): String = when (message.role) {
    "user" -> com.matheus.app.ai.UserIdentity.name
    "tool" -> "نتيجة تنفيذ"
    else -> "Matheux"
}

private fun replyAuthorColor(message: MatheuxMessage): Color = when (message.role) {
    "user" -> ChatAccent
    "tool" -> Color(0xFFFFD08A)
    else -> ChatGold
}

@Composable
private fun ChatBubble(message: MatheuxMessage, replyTarget: MatheuxMessage? = null) {
    val mine = message.role == "user"
    val tool = message.role == "tool"
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Top) {
        if (!mine) {
            val avatar = remember(context) { MatheuxAvatar.bitmap(context) }
            if (avatar != null) {
                Image(
                    bitmap = avatar.asImageBitmap(), contentDescription = "Matheux",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(30.dp).clip(CircleShape).border(1.dp, ChatGoldSoft, CircleShape)
                )
                Spacer(Modifier.width(6.dp))
            }
        }
        Surface(
            color = when { mine -> BubbleMine; tool -> BubbleTool; else -> BubbleTheirs },
            shape = RoundedCornerShape(
                topStart = 12.dp, topEnd = 12.dp,
                bottomStart = if (mine) 12.dp else 2.dp,
                bottomEnd = if (mine) 2.dp else 12.dp
            ),
            modifier = Modifier.fillMaxWidth(0.86f)
                .then(if (tool) Modifier.border(1.dp, ChatGoldSoft, RoundedCornerShape(12.dp)) else Modifier)
        ) {
            Column(Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
                if (tool) Text("⚙ نتيجة تنفيذ", color = ChatGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                if (message.pinned) Text("📌 مهمة مثبّتة قيد التنفيذ", color = ChatGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                replyTarget?.let { target ->
                    Surface(
                        color = Color.Black.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 5.dp)
                    ) {
                        Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                            Box(
                                Modifier.width(3.dp).height(28.dp)
                                    .background(replyAuthorColor(target), RoundedCornerShape(2.dp))
                            )
                            Spacer(Modifier.width(7.dp))
                            Column {
                                Text(
                                    replyAuthorLabel(target), color = replyAuthorColor(target),
                                    fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                                )
                                Text(
                                    target.text, color = ChatMuted, fontSize = 11.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                if (message.attachments.isNotEmpty()) {
                    message.attachments.forEach { name ->
                        Text("📎 $name", color = ChatGold, fontSize = 11.sp)
                    }
                }
                if (message.voiceAudioPath != null) {
                    // Batch 14 item 1: voice note stays a voice note.
                    com.matheus.app.ui.VoiceNotePlayer(
                        audioPath = message.voiceAudioPath,
                        durationSec = message.voiceDurationSec,
                        peaks = message.voicePeaks,
                        accent = ChatGold
                    )
                } else {
                    // Full text, selectable, never ellipsized; internal
                    // tokens/absent tags never shown in this 1:1 chat.
                    val display = if (mine) message.text else
                        com.matheus.app.ai.workshop.ChatContextGuard
                            .stripAbsentTags(
                                message.text, setOf("gemini"),
                                com.matheus.app.ai.workshop.WorkshopAgents.all
                            )
                    SelectionContainer { Text(display, color = ChatSilver, fontSize = 13.sp, lineHeight = 19.sp) }
                }
                message.reaction?.let { reaction ->
                    Surface(color = ChatPanel, shape = CircleShape, modifier = Modifier.align(Alignment.End).border(1.dp, ChatGoldSoft, CircleShape)) {
                        Text(reaction, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
                if (message.evidenceIds.isNotEmpty()) Text("أدلة: ${message.evidenceIds.size}", color = ChatMuted, fontSize = 9.sp)
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.createdAt)),
                        color = ChatMuted, fontSize = 9.sp
                    )
                    if (mine) {
                        Spacer(Modifier.width(3.dp))
                        Icon(Icons.Default.DoneAll, null, tint = Color(0xFF53BDEB), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

/** Dark, eerie chat backdrop: moon, mist and flocks of crows drawn in code. */
@Composable
private fun CrowBackground(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "crows")
    val drift by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(26_000), RepeatMode.Reverse), label = "drift"
    )
    Canvas(modifier) {
        // Moon
        drawCircle(Color(0xFFD8D2BE).copy(alpha = 0.16f), radius = size.minDimension * 0.16f,
            center = Offset(size.width * 0.82f, size.height * 0.13f))
        drawCircle(Color(0xFF07120E).copy(alpha = 0.55f), radius = size.minDimension * 0.145f,
            center = Offset(size.width * 0.86f, size.height * 0.11f))
        // Mist bands
        repeat(5) { band ->
            val y = size.height * (0.18f + band * 0.18f)
            drawLine(Color(0xFF9DB4A8).copy(alpha = 0.045f), Offset(0f, y), Offset(size.width, y - 30f), strokeWidth = 26f)
        }
        // Crow flocks: simple two-arc silhouettes at varied depth.
        val crow = Color(0xFF050807).copy(alpha = 0.85f)
        val flock = listOf(
            Triple(0.14f, 0.10f, 15f), Triple(0.26f, 0.16f, 11f), Triple(0.38f, 0.08f, 18f),
            Triple(0.55f, 0.15f, 12f), Triple(0.66f, 0.07f, 16f), Triple(0.20f, 0.30f, 9f),
            Triple(0.72f, 0.28f, 10f), Triple(0.46f, 0.24f, 8f), Triple(0.88f, 0.34f, 12f),
            Triple(0.08f, 0.46f, 8f), Triple(0.92f, 0.55f, 9f), Triple(0.60f, 0.42f, 7f)
        )
        flock.forEachIndexed { index, (fx, fy, wing) ->
            val cx = size.width * fx + (drift - 0.5f) * 36f * (if (index % 2 == 0) 1f else -1f)
            val cy = size.height * fy + kotlin.math.sin((drift * 6.28f) + index) * 5f
            val flap = wing * (0.55f + 0.45f * kotlin.math.abs(kotlin.math.sin(drift * 12.56f + index * 1.7f)))
            val path = Path().apply {
                moveTo(cx - wing, cy - flap * 0.55f)
                quadraticBezierTo(cx - wing * 0.45f, cy + flap * 0.25f, cx, cy)
                quadraticBezierTo(cx + wing * 0.45f, cy + flap * 0.25f, cx + wing, cy - flap * 0.55f)
                quadraticBezierTo(cx + wing * 0.4f, cy - flap * 0.1f, cx, cy + wing * 0.22f)
                quadraticBezierTo(cx - wing * 0.4f, cy - flap * 0.1f, cx - wing, cy - flap * 0.55f)
                close()
            }
            drawPath(path, crow)
            drawCircle(crow, radius = wing * 0.16f, center = Offset(cx + wing * 0.28f, cy - wing * 0.08f))
        }
        // Faint circuit traces keep the lab identity under the crows.
        val line = ChatGold.copy(alpha = 0.035f)
        var y = 92f
        while (y < size.height) {
            drawLine(line, Offset(30f, y), Offset(size.width - 30f, y), strokeWidth = 1f)
            y += 138f
        }
    }
}

/** WhatsApp-style animated typing dots. */
@Composable
private fun TypingDots() {
    val transition = rememberInfiniteTransition(label = "typing")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(450, delayMillis = index * 150), RepeatMode.Reverse),
                label = "dot$index"
            )
            Box(Modifier.size(7.dp).background(ChatAccent.copy(alpha = alpha), CircleShape))
        }
    }
}

/** Short send chirp; failures are silent. */
private fun playSendSound() {
    runCatching {
        val tone = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 55)
        tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 110)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { tone.release() } }, 250)
    }
}

@Composable private fun FlowRow(horizontalArrangement: Arrangement.Horizontal, content: @Composable RowScope.() -> Unit) { Row(horizontalArrangement = horizontalArrangement, modifier = Modifier.fillMaxWidth(), content = content) }
