package com.matheus.app.ai.connectors

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matheus.app.ai.ApiKeyVault
import com.matheus.app.ai.MatheuxSettingsStore
import com.matheus.app.ai.ProviderReadinessStore
import com.matheus.app.ai.workshop.BulkExtractMode
import com.matheus.app.ai.workshop.BulkKeyIntake
import com.matheus.app.ai.workshop.KeyPoolStore
import com.matheus.app.ai.workshop.SmartKeyIntake
import com.matheus.app.ai.workshop.WorkshopAgents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * واجهات بنود 2+3+6 داخل شاشة الإعدادات (MatheuxUi يستدعيها كعناصر
 * في قائمته): موصّلات ببحث وتبويب متوفرة/متصلة وفئات، مفتاح من
 * إعدادات وكيل مختار، ولصق مفاتيح متعددة. لا قوائم كسولة متداخلة
 * (درس انهيار التفعيل): كل شيء أعمدة عادية داخل عنصر واحد.
 */

private val Panel = Color(0xFF10201A)
private val PanelSelected = Color(0xFF16382A)
private val Muted = Color(0xFF9DB4A8)
private val Silver = Color(0xFFF2EFE6)
private val Accent = Color(0xFF1DBE8B)
private val Gold = Color(0xFFC9A44C)
private val Green = Color(0xFF8FE0A7)
private val Amber = Color(0xFFFFD08A)
private val RedSoft = Color(0xFFFF8A8A)

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) PanelSelected else Panel,
        shape = RoundedCornerShape(50),
        modifier = Modifier
            .border(1.dp, if (selected) Accent else Muted.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable { onClick() }
    ) {
        Text(
            label,
            color = if (selected) Green else Silver,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun StatusDot(status: ConnectorStatus) {
    Box(
        Modifier.size(10.dp).clip(CircleShape).background(
            when (status) {
                ConnectorStatus.CONNECTED -> Color(0xFF2ECC71)
                ConnectorStatus.SAVED_UNTESTED, ConnectorStatus.TEST_FAILED ->
                    Color(0xFFF5B041)
                ConnectorStatus.NOT_CONNECTED -> Color(0xFFE74C3C)
            }
        )
    )
}

/** بند 3: اختيار وكيل وإضافة مفتاح API من إعداداته الخاصة. */
@Composable
fun AgentKeySection(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var agentId by remember { mutableStateOf(WorkshopAgents.all.first().id) }
    val agent = WorkshopAgents.byId(agentId) ?: WorkshopAgents.all.first()
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val vault = remember(context) { ApiKeyVault(context) }
    val poolCount = remember(agentId, refresh) {
        val pool = KeyPoolStore(context).forProvider(agent.provider).size
        val primary = if (runCatching {
                vault.has(agent.provider, MatheuxSettingsStore(context).keyId(agent.provider))
            }.getOrDefault(false)
        ) 1 else 0
        pool + primary
    }

    Surface(
        color = Panel, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, Accent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "👤 مفتاح من إعدادات الوكيل نفسه",
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp
            )
            Text(
                "اختر وكيلاً والصق مفتاح مزوّده هنا: يُختبر رسمياً ضد مزوّد هذا الوكيل فقط، " +
                    "فإن نجح انضم لمجمّع مفاتيحه وفُعّل فوراً، وإن كان لمزوّد آخر بُلّغت بصدق ولم يُحفظ.",
                color = Muted, fontSize = 11.sp, lineHeight = 16.sp
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WorkshopAgents.all.forEach { candidate ->
                    Chip(
                        "${candidate.arabicName.ifBlank { candidate.displayName }} • ${candidate.provider.title}",
                        candidate.id == agentId
                    ) { agentId = candidate.id; result = "" }
                }
            }
            Text(
                "${agent.displayName} (${agent.arabicName}) — مزوّده ${agent.provider.title}، " +
                    "مفاتيحه المحفوظة حالياً: $poolCount",
                color = Silver, fontSize = 12.sp
            )
            OutlinedTextField(
                key, { key = it.trim() },
                label = { Text("مفتاح ${agent.provider.title} لـ${agent.arabicName}") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !busy && key.length >= 12,
                onClick = {
                    val pasted = key
                    val chosenAgent = agent
                    busy = true
                    result = "جارٍ اختبار المفتاح رسمياً لدى ${chosenAgent.provider.title}…"
                    scope.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            SmartKeyIntake.probeAndInstallForAgent(
                                pasted, chosenAgent.id,
                                ApiKeyVault(context),
                                MatheuxSettingsStore(context),
                                ProviderReadinessStore(context),
                                KeyPoolStore(context)
                            )
                        }
                        busy = false
                        result = outcome.messageAr
                        if (outcome.ok) {
                            key = ""
                            refresh++
                            onChanged()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (busy) "جارٍ الفحص…" else "اختبر وفعّل ${agent.arabicName} بهذا المفتاح")
            }
            if (result.isNotBlank()) {
                Text(result, color = Silver, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }
}

/** بند 6: لصق أكثر من 10 مفاتيح في حقل واحد. */
@Composable
fun BulkKeysSection(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("") }

    Surface(
        color = Panel, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
            .border(1.5.dp, Gold, RoundedCornerShape(16.dp))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "🗝🗝 لصق مفاتيح كثيرة دفعة واحدة",
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp
            )
            Text(
                "الصق أكثر من 10 مفاتيح هنا كما هي (أسطر/فواصل/نص حولها، حتى 50): " +
                    "يستخرجها التطبيق، يزيل المكرر، يختبر كل مفتاح رسمياً واحداً واحداً، " +
                    "يدمج الناجح في مجمّعات مزوّديه ويوزّعه بعدالة على الوكلاء. " +
                    "التقرير مزوّد/حالة فقط دون أي جزء من أي مفتاح.",
                color = Muted, fontSize = 11.sp, lineHeight = 16.sp
            )
            OutlinedTextField(
                text, { text = it.take(30_000) },
                label = { Text("الصق كل المفاتيح هنا") },
                minLines = 3, maxLines = 6,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !busy && text.isNotBlank(),
                onClick = {
                    val pasted = text
                    busy = true
                    report = "جارٍ استخراج المفاتيح واختبارها واحداً واحداً رسمياً…"
                    scope.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            BulkKeyIntake.installAll(
                                pasted, BulkExtractMode.SETTINGS_FIELD,
                                ApiKeyVault(context),
                                MatheuxSettingsStore(context),
                                ProviderReadinessStore(context),
                                KeyPoolStore(context)
                            )
                        }
                        busy = false
                        report = outcome.reportAr()
                        if (outcome.handled) {
                            text = ""
                            onChanged()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (busy) "جارٍ المعالجة…" else "استخرج واختبر وادمج الكل")
            }
            if (report.isNotBlank()) {
                Text(report, color = Silver, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }
}

private enum class ConnectorTab { AVAILABLE, CONNECTED }

/** بند 2: الموصّلات — بحث، تبويب متوفرة/متصلة، فئات، مميزة أولاً. */
@Composable
fun ConnectorsSection(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { ConnectorStore(context) }
    var expandedSection by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(ConnectorTab.AVAILABLE) }
    var category by remember { mutableStateOf<ConnectorCategory?>(null) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var fieldValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf("") }

    val states = remember(refresh, expandedSection) {
        ConnectorCatalog.all.associate { it.id to store.state(it) }
    }
    val connectedCount = states.values.count { it.isConnected }
    val withCredentials = remember(refresh, expandedSection) {
        ConnectorCatalog.all.filter { store.hasCredentials(it.id) }.map { it.id }.toSet()
    }

    // عند فتح موصّل: الحقول غير السرية تُملأ من المحفوظ، والسرية تبقى
    // فارغة (لا تُعرض أبداً) مع إشارة أنها محفوظة إن وُجدت.
    LaunchedEffect(expandedId) {
        val def = expandedId?.let { ConnectorCatalog.byId(it) }
        statusText = ""
        fieldValues = if (def == null) emptyMap() else {
            val saved = store.credentials(def.id)
            def.fields.filter { !it.secret }
                .associate { it.id to (saved[it.id] ?: "") }
        }
    }

    Surface(
        color = Panel, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
            .border(1.5.dp, Accent, RoundedCornerShape(16.dp))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { expandedSection = !expandedSection },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "🔌 الموصّلات",
                        color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp
                    )
                    Text(
                        "اربط GitHub وGmail والتقويم وDrive وInstagram وPlaid وغيرها " +
                            "برمز/مفتاح رسمي من حسابك، فيستعملها الوكلاء كأدوات حقيقية " +
                            "(قراءة مباشرة، كتابة بإذنك). متصل فعلياً الآن: $connectedCount " +
                            "من ${ConnectorCatalog.all.size}. اضغط للفتح/الإغلاق.",
                        color = Muted, fontSize = 11.sp, lineHeight = 16.sp
                    )
                }
                Text(if (expandedSection) "▲" else "▼", color = Accent, fontSize = 16.sp)
            }

            if (expandedSection) {
                OutlinedTextField(
                    query, { query = it.take(60) },
                    label = { Text("بحث عن موصّل") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("المتوفرة (${ConnectorCatalog.all.size})", tab == ConnectorTab.AVAILABLE) {
                        tab = ConnectorTab.AVAILABLE
                    }
                    Chip("المتصلة ($connectedCount)", tab == ConnectorTab.CONNECTED) {
                        tab = ConnectorTab.CONNECTED
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Chip("الكل", category == null) { category = null }
                    ConnectorCategory.values().forEach { cat ->
                        Chip(cat.titleAr, category == cat) { category = cat }
                    }
                }
                Text(
                    "«متصل» تعني نجاح اختبار حقيقي عبر API الرسمي بنفس البيانات؛ " +
                        "المحفوظ غير المختبر يظهر في «المتصلة» بحالته الصادقة حتى تختبره. " +
                        "البيانات تُحفظ مشفرة (Android Keystore + AES-GCM) ولا تظهر أبداً، " +
                        "ولا تُدخل كلمة سر حسابك في أي موصّل.",
                    color = Muted, fontSize = 11.sp, lineHeight = 16.sp
                )

                val shown = ConnectorCatalog.search(query, category).filter { def ->
                    tab == ConnectorTab.AVAILABLE || def.id in withCredentials
                }
                if (shown.isEmpty()) {
                    Text(
                        if (tab == ConnectorTab.CONNECTED)
                            "لا موصّل مربوط بعد. اربط أول خدمة من تبويب «المتوفرة»."
                        else "لا موصّل يطابق «$query».",
                        color = Muted, fontSize = 12.sp
                    )
                }
                shown.forEach { def ->
                    val state = states[def.id]
                        ?: ConnectorState(ConnectorStatus.NOT_CONNECTED, "")
                    val isExpanded = expandedId == def.id
                    Surface(
                        color = if (isExpanded) PanelSelected else Color(0xFF0B1A13),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                            .border(
                                if (isExpanded) 1.5.dp else 0.dp,
                                if (isExpanded) Accent else Color.Transparent,
                                RoundedCornerShape(12.dp)
                            )
                    ) {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { expandedId = if (isExpanded) null else def.id },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                StatusDot(state.status)
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        def.title + if (def.featured) " ★" else "",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold, fontSize = 14.sp
                                    )
                                    Text(
                                        "${def.category.titleAr} • ${state.arabicLabel()}",
                                        color = when (state.status) {
                                            ConnectorStatus.CONNECTED -> Green
                                            ConnectorStatus.NOT_CONNECTED -> Muted
                                            else -> Amber
                                        },
                                        fontSize = 11.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(if (isExpanded) "▲" else "▼", color = Accent, fontSize = 13.sp)
                            }

                            if (isExpanded) {
                                Text(def.descriptionAr, color = Silver, fontSize = 12.sp, lineHeight = 17.sp)
                                Text(
                                    "طريقة الربط: ${def.authKind.titleAr}" +
                                        if (def.scopesAr.isNotBlank()) " — الصلاحيات: ${def.scopesAr}" else "",
                                    color = Muted, fontSize = 11.sp, lineHeight = 16.sp
                                )
                                Text(def.setupStepsAr, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                                def.requirementsAr?.let { requirements ->
                                    Text(
                                        "⚠ متطلبات المزوّد: $requirements",
                                        color = Amber, fontSize = 11.sp, lineHeight = 16.sp
                                    )
                                }
                                if (state.messageAr.isNotBlank()) {
                                    Text(
                                        state.messageAr,
                                        color = if (state.isConnected) Green else Amber,
                                        fontSize = 11.sp, lineHeight = 16.sp
                                    )
                                }
                                val saved = remember(def.id, refresh) { store.credentials(def.id) }
                                def.fields.forEach { field ->
                                    val savedSecret = field.secret && saved[field.id] != null
                                    OutlinedTextField(
                                        value = fieldValues[field.id] ?: "",
                                        onValueChange = { value ->
                                            fieldValues = fieldValues + (field.id to value)
                                        },
                                        label = {
                                            Text(
                                                field.labelAr +
                                                    if (savedSecret) " (محفوظ مشفراً — اتركه فارغاً للإبقاء)" else ""
                                            )
                                        },
                                        placeholder = if (field.hintAr.isNotBlank()) {
                                            { Text(field.hintAr, fontSize = 11.sp) }
                                        } else null,
                                        singleLine = true,
                                        visualTransformation = if (field.secret) {
                                            PasswordVisualTransformation()
                                        } else VisualTransformation.None,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        enabled = busyId == null,
                                        onClick = {
                                            val entered = fieldValues
                                                .mapValues { it.value.trim() }
                                                .filterValues { it.isNotEmpty() }
                                            // حقل سري فارغ = إبقاء المحفوظ؛ غيره يستبدل.
                                            val merged = saved + entered
                                            busyId = def.id
                                            statusText = "جارٍ الحفظ المشفر واختبار الاتصال رسمياً بـ${def.title}…"
                                            scope.launch {
                                                val newState = withContext(Dispatchers.IO) {
                                                    ConnectorExecutor(store)
                                                        .testAndRecord(def, merged)
                                                }
                                                busyId = null
                                                statusText = newState.messageAr
                                                if (newState.isConnected) {
                                                    fieldValues = def.fields
                                                        .filter { !it.secret }
                                                        .associate { it.id to (merged[it.id] ?: "") }
                                                    onChanged()
                                                }
                                                refresh++
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            if (busyId == def.id) "جارٍ الاختبار…"
                                            else "احفظ واختبر الاتصال"
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(def.setupUrl))
                                                )
                                            }.onFailure {
                                                statusText = "تعذّر فتح صفحة ${def.title} الرسمية."
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("صفحة الربط الرسمية") }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        enabled = busyId == null && def.id in withCredentials,
                                        onClick = {
                                            busyId = def.id
                                            statusText = "جارٍ إعادة اختبار ${def.title} بالبيانات المحفوظة…"
                                            scope.launch {
                                                val newState = withContext(Dispatchers.IO) {
                                                    ConnectorExecutor(store).testAndRecord(def)
                                                }
                                                busyId = null
                                                statusText = newState.messageAr
                                                refresh++
                                                if (newState.isConnected) onChanged()
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("إعادة اختبار المحفوظ") }
                                    if (def.id in withCredentials) {
                                        TextButton(onClick = {
                                            store.disconnect(def.id)
                                            fieldValues = emptyMap()
                                            statusText = "فُصل ${def.title} وحُذفت بياناته من الجهاز."
                                            refresh++
                                            onChanged()
                                        }) { Text("فصل وحذف البيانات", color = RedSoft, fontSize = 12.sp) }
                                    }
                                }
                                if (statusText.isNotBlank()) {
                                    Text(statusText, color = Silver, fontSize = 12.sp, lineHeight = 17.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
