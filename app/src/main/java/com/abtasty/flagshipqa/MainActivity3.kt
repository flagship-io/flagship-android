package com.abtasty.flagshipqa

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abtasty.flagship.hits.Event
import com.abtasty.flagship.hits.Screen
import com.abtasty.flagship.hits.Transaction
import com.abtasty.flagship.main.Flagship
import com.abtasty.flagship.main.FlagshipConfig
import com.abtasty.flagship.utils.LogManager
import com.abtasty.flagship.visitor.Visitor
import com.abtasty.flagship.wingify.WingifyEventKeys
import com.abtasty.flagshipqa.ui.theme.FlagshipandroidTheme
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.interfaces.logger.LogTransport
import com.wingify.models.user.WingifyInitOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

private const val WINGIFY_LOG_PREFIX = "Flagship-QA"
private const val WINGIFY_LOG_TAG = "Wingify-FME"

private const val AB_FLAG_KEY = "btn_color"
private const val WINGIFY_FLAG_KEY = "featureFlagTest1"
private const val WINGIFY_VAR_1 = "fft1_var1"
private const val WINGIFY_VAR_2 = "fft1_var2"

/** Wingify lines that matter for deferred-expose QA (shown in on-screen log). */
private val WINGIFY_VERIFY_MARKERS = listOf(
    "Deferred variationShown",
    "Exposing deferred",
    "variationShown already sent",
    "contextExposed",
    "Impression built for vwo_variationShown",
    "Batch: Finished uploading",
    "Send GetFlag Impression",
    "getFlags batch",
    "IMPRESSION_DEFERRED",
    "Wingify Client initialized",
    "API called: getFlags",
    "Wingify trackEvent sent",
    "trackEvent",
    "IMPRESSION_FOR_TRACK_GOAL",
)

/**
 * End-to-end dual-SDK getFlag test screen (AB Tasty + Wingify),
 * mirroring the web/Node.js QA harness flow.
 */
class MainActivity3 : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FlagshipandroidTheme(dynamicColor = false) {
                DualSdkE2EScreen(application = application)
            }
        }
    }
}

private enum class SdkUiState { Waiting, Ready, Error }

@Composable
fun DualSdkE2EScreen(application: android.app.Application?) {
    val scope = rememberCoroutineScope()
    val logs = remember { mutableStateListOf<String>() }

    var statusText by remember { mutableStateOf("Waiting to start…") }
    var statusState by remember { mutableStateOf(SdkUiState.Waiting) }
    var sdkStarted by remember { mutableStateOf(false) }

    var visitorId by remember { mutableStateOf("") }
    var visitor by remember { mutableStateOf<Visitor?>(null) }

    var abTastyValue by remember { mutableStateOf("—") }
    var wingifyValue by remember { mutableStateOf("—") }
    var abButtonColor by remember { mutableStateOf<Color?>(null) }
    var wingifyCta by remember { mutableStateOf("Wingify CTA") }
    var lastWingifyFlag by remember { mutableStateOf<com.abtasty.flagship.model.Flag?>(null) }

    var fetchEnabled by remember { mutableStateOf(false) }
    var trackEnabled by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "[$time] $msg"
        logs.add(0, line)
        if (logs.size > 300) logs.removeAt(logs.lastIndex)
        Log.d(WINGIFY_LOG_TAG, msg)
    }

    fun logStep(step: String) {
        log("======== $step ========")
    }

    fun logExpect(msg: String) = log("EXPECT: $msg")

    fun logResult(msg: String) = log("RESULT: $msg")

    fun logCheck(pass: Boolean, msg: String) {
        log(if (pass) "PASS: $msg" else "FAIL: $msg")
    }

    fun isWingifyVerifyLine(message: String): Boolean =
        WINGIFY_VERIFY_MARKERS.any { message.contains(it, ignoreCase = true) }

    fun updateStatus(text: String, state: SdkUiState) {
        statusText = text
        statusState = state
    }

    fun startSdk() {
        if (application == null || busy) return
        busy = true
        scope.launch {
            try {
                updateStatus("Initializing SDK…", SdkUiState.Waiting)
                logStep("START SDK")
                log("Starting Flagship + Wingify (sv=2.0.1-local expected)")

                val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                val wingifyTransport = mutableMapOf<String, Any>(
                    "defaultTransport" to object : LogTransport {
                        override fun log(level: LogLevelEnum, message: String?) {
                            if (message == null) return
                            Log.d(WINGIFY_LOG_TAG, message)
                            if (isWingifyVerifyLine(message)) {
                                mainHandler.post { log("WINGIFY: $message") }
                            }
                        }
                    }
                )

                val wingifyOptions = WingifyInitOptions().apply {
                    accountId = 951881
                    sdkKey = BuildConfig.WINGIFY_SDK_KEY
                    pollInterval = 600_000
                    context = application
                    logger = mutableMapOf(
                        "prefix" to WINGIFY_LOG_PREFIX,
                        "transports" to listOf(wingifyTransport)
                    )
                }

                withContext(Dispatchers.IO) {
                    Flagship.start(
                        application,
                        envId = BuildConfig.FLAGSHIP_ENV_ID,
                        apiKey = BuildConfig.FLAGSHIP_API_KEY,
                        config = FlagshipConfig.DecisionApi()
                            .withLogLevel(LogManager.Level.ALL)
                            .withFlagshipStatusListener { status ->
                                log("Flagship status → $status")
                            },
                        wingifyInitOptions = wingifyOptions
                    ).await()
                }

                sdkStarted = true
                val status = Flagship.getStatus()
                logResult("SDK Status=$status")
                log("Logcat filter: $WINGIFY_LOG_TAG")
                logExpect("Wingify Client initialized (full SDK + QA lines on $WINGIFY_LOG_TAG)")
                val metrics = WingifyEventKeys.snapshot().sorted()
                log(
                    "WingifyEventKeys after start (${metrics.size}): " +
                        (metrics.joinToString().ifEmpty { "(empty — wait for Wingify init; use button 8 after ready)" })
                )
                updateStatus("SDK Initialized ($status)", SdkUiState.Ready)
            } catch (e: Exception) {
                log("FAIL: Start error: ${e.message}")
                updateStatus("Error", SdkUiState.Error)
            } finally {
                busy = false
            }
        }
    }

    fun createVisitor() {
        if (!sdkStarted) {
            log("FAIL: Start the SDK first")
            return
        }
        logStep("CREATE VISITOR")
        val id = "android_test_user_${Random.nextInt(0, 1000)}"
        visitorId = id
        log("visitorId=$id consent=true context={isVip,device,ipAddress}")

        visitor = Flagship.newVisitor(id, true)
            .context(
                hashMapOf(
                    "isVip" to true,
                    "device" to "mobile",
                    "ipAddress" to "117.207.66.154"
                )
            )
            .build()

        abTastyValue = "—"
        wingifyValue = "—"
        abButtonColor = null
        wingifyCta = "Wingify CTA"
        lastWingifyFlag = null
        fetchEnabled = true
        trackEnabled = true
        logResult("Visitor ready — tap [1] Fetch Flags next")
    }

    fun runAction(label: String, block: suspend (Visitor) -> Unit) {
        val current = visitor ?: run {
            log("FAIL: Create a visitor first")
            return
        }
        if (busy) return
        busy = true
        scope.launch {
            try {
                logStep(label)
                block(current)
                log("✓ $label finished")
            } catch (e: Exception) {
                log("FAIL: $label — ${e.message}")
                Log.e(WINGIFY_LOG_TAG, label, e)
                updateStatus("Error", SdkUiState.Error)
            } finally {
                busy = false
            }
        }
    }

    /** Fetch only — expect Deferred variationShown, no upload. */
    fun fetchFlagsOnly() = runAction("1. fetchFlags (deferred, no expose)") { current ->
        updateStatus("Fetching Flags…", SdkUiState.Waiting)
        logExpect("WINGIFY: Deferred variationShown… for features")
        logExpect("NO 'Batch: Finished uploading' / NO 'getFlags batch' of variationShown")
        withContext(Dispatchers.IO) { current.fetchFlags().await() }

        val collection = current.getFlags()
        val keys = collection.keys()
        val wingifyExists = current.getFlag(WINGIFY_FLAG_KEY).exists()
        logResult("getFlags().size=${collection.size()} keys=${keys.size}")
        logResult("$WINGIFY_FLAG_KEY.exists=$wingifyExists status=${current.getFlag(WINGIFY_FLAG_KEY).status}")
        logCheck(wingifyExists, "$WINGIFY_FLAG_KEY assigned after fetch")
        log("VERIFY: scroll WINGIFY lines above for 'Deferred variationShown'")
        log("VERIFY: if you see 'Batch… getFlags batch' with variationShown → FAIL (auto-expose)")
        updateStatus("Ready — flags fetched (deferred)", SdkUiState.Ready)
    }

    /** Multi-var without variableKey — expect ERROR + default, no expose. */
    fun readMultiVarWithoutKey() = runAction("2. value() multi-var NO variableKey") { current ->
        logExpect("Flagship ERROR: multiple Wingify variables + return default")
        logExpect("NO Exposing deferred / NO variationShown upload")
        val fallback = "MULTI_VAR_FALLBACK"
        val v = current.getFlag(WINGIFY_FLAG_KEY).value(fallback, visitorExposed = true)
        wingifyValue = "no-key → $v"
        logResult("returned=$v")
        logCheck(v == fallback, "returned default `$fallback` (multi-var guard)")
        log("VERIFY: Logcat Flagship / app for FLAG_WINGIFY_MULTI_VARIABLE / multi-var ERROR")
    }

    /** Read with variableKey, no expose. */
    fun readValueNoExpose() = runAction("3. value(varKey, visitorExposed=false)") { current ->
        logExpect("Return variable values; NO Exposing deferred; NO batch upload")
        val flag = current.getFlag(WINGIFY_FLAG_KEY)
        lastWingifyFlag = flag
        val v1 = flag.value("fallback", visitorExposed = false, variableKey = WINGIFY_VAR_1)
        val v2 = flag.value("fallback", visitorExposed = false, variableKey = WINGIFY_VAR_2)
        wingifyValue = "$WINGIFY_VAR_1=$v1 | $WINGIFY_VAR_2=$v2"
        wingifyCta = v1 ?: "Wingify CTA"
        logResult("$WINGIFY_VAR_1=$v1")
        logResult("$WINGIFY_VAR_2=$v2")
        logCheck(v1 != null && v1 != "fallback", "$WINGIFY_VAR_1 resolved from Wingify")
        log("VERIFY: no new 'Exposing deferred' / 'Send GetFlag Impression' after this step")
    }

    /** Read with variableKey + default expose (visitorExposed=true). */
    fun readValueWithExpose() = runAction("4. value(varKey, visitorExposed=true)") { current ->
        logExpect("WINGIFY: Exposing deferred variationShown from stash…")
        logExpect("Batch: Finished uploading N events… triggered by Send GetFlag Impression")
        val flag = current.getFlag(WINGIFY_FLAG_KEY)
        lastWingifyFlag = flag
        val v1 = flag.value("fallback", visitorExposed = true, variableKey = WINGIFY_VAR_1)
        wingifyValue = "$WINGIFY_VAR_1=$v1 (exposed)"
        wingifyCta = v1 ?: "Wingify CTA"
        logResult("$WINGIFY_VAR_1=$v1 (visitorExposed=true)")
        log("VERIFY: look for WINGIFY 'Exposing deferred…' then batch upload")
        log("VERIFY: second expose on same flag should say 'variationShown already sent'")
    }

    /** Explicit visitorExposed after a prior no-expose read on the same Flag handle. */
    fun callVisitorExposed() = runAction("5. visitorExposed()") { current ->
        logExpect("contextExposed → Exposing deferred… (or already-sent no-op)")
        val flag = lastWingifyFlag ?: current.getFlag(WINGIFY_FLAG_KEY).also {
            lastWingifyFlag = it
            val primed = it.value("fallback", visitorExposed = false, variableKey = WINGIFY_VAR_1)
            logResult("(auto-prime) value(false) → $primed on new Flag handle")
        }
        flag.visitorExposed()
        logResult("visitorExposed() called on Flag($WINGIFY_FLAG_KEY)")
        log("VERIFY: WINGIFY expose line OR 'already sent' no-op")
    }

    /** Bulk expose all Wingify (+ ABT consumed) flags. */
    fun callExposeAll() = runAction("6. getFlags().exposeAll()") { current ->
        val collection = current.getFlags()
        logExpect("contextExposed for every Wingify key in collection (size=${collection.size()})")
        logResult("keys=${collection.keys()}")
        collection.exposeAll()
        log("VERIFY: multiple Exposing deferred / already-sent lines for Wingify features")
    }

    /** AB Tasty flag value (Activate path). */
    fun readAbTasty() = runAction("7. ABT value($AB_FLAG_KEY) + Activate") { current ->
        logExpect("AB Tasty Activate hit (NOT Wingify variationShown for this key)")
        val buttonColor = current.getFlag(AB_FLAG_KEY).value("blue", visitorExposed = true)
        abTastyValue = buttonColor?.toString() ?: "null"
        abButtonColor = parseCssColor(buttonColor?.toString())
        logResult("$AB_FLAG_KEY=$buttonColor exists=${current.getFlag(AB_FLAG_KEY).exists()}")
        logCheck(
            current.getFlag(AB_FLAG_KEY).metadata().campaignType != "wingify",
            "campaignType is AB Tasty (not wingify)"
        )
    }

    fun sendTracking(action: String, label: String) = runAction("sendHit($action)") { current ->
        val ownedByWingify = WingifyEventKeys.isWingifyEvent(action)
        if (ownedByWingify) {
            logExpect("Wingify trackEvent('$action') only — AB Tasty batch skipped")
        } else {
            logExpect("AB Tasty Event hit queued (action='$action' not in Wingify metrics)")
        }
        log("WingifyEventKeys contains '$action' = $ownedByWingify")
        withContext(Dispatchers.IO) {
            current.sendHit(
                Event(Event.EventCategory.ACTION_TRACKING, action)
                    .withEventLabel(label)
                    .withEventValue(1)
            )
        }
        logResult(
            if (ownedByWingify) "$label → Wingify trackEvent action=$action"
            else "$label → AB Tasty queue action=$action"
        )
    }

    fun dumpWingifyEventKeys() {
        val keys = WingifyEventKeys.snapshot().sorted()
        logStep("WingifyEventKeys.snapshot()")
        if (keys.isEmpty()) {
            log("RESULT: (empty) — start SDK with Wingify, or metrics not loaded yet")
        } else {
            logResult("cached metrics (${keys.size}): ${keys.joinToString()}")
        }
    }

    fun sendWingifyOwnedEvent() = runAction("sendHit Wingify-owned") { current ->
        val keys = WingifyEventKeys.snapshot()
        val action = when {
            keys.contains("e1") -> "e1"
            keys.isNotEmpty() -> keys.first()
            else -> {
                log("FAIL: no Wingify metrics cached — Start SDK first / check account metrics")
                return@runAction
            }
        }
        logExpect("exclusive Wingify trackEvent('$action')")
        log("Using metric from WingifyEventKeys: $action")
        withContext(Dispatchers.IO) {
            current.sendHit(
                Event(Event.EventCategory.ACTION_TRACKING, action)
                    .withEventLabel("QA Wingify-owned")
                    .withEventValue(1)
            )
        }
        logResult("sent; verify WINGIFY: trackEvent / IMPRESSION_FOR_TRACK_GOAL for $action")
        logCheck(WingifyEventKeys.isWingifyEvent(action), "action is Wingify-owned")
    }

    fun sendAbOnlyEvent() = runAction("sendHit AB-only") { current ->
        val action = "ab_only_qa_event"
        logExpect("AB Tasty Event hit queued (action='$action' not in Wingify metrics)")
        log("WingifyEventKeys contains '$action' = ${WingifyEventKeys.isWingifyEvent(action)}")
        withContext(Dispatchers.IO) {
            current.sendHit(
                Event(Event.EventCategory.ACTION_TRACKING, action)
                    .withEventLabel("AB-only QA")
                    .withEventValue(1)
            )
        }
        logResult("AB-only → AB Tasty queue action=$action")
        logCheck(!WingifyEventKeys.isWingifyEvent(action), "action is NOT Wingify-owned")
    }

    fun sendTransactionHit() = runAction("sendHit(Transaction)") { current ->
        val owned = WingifyEventKeys.isWingifyEvent("transaction")
        if (owned) {
            logExpect("Wingify trackEvent('transaction') only")
        } else {
            logExpect("AB Tasty Transaction hit (no 'transaction' metric in Wingify settings)")
        }
        withContext(Dispatchers.IO) {
            current.sendHit(
                Transaction("qa-tid-${System.currentTimeMillis()}", "qa_checkout")
                    .withTotalRevenue(9.99f)
                    .withCurrency("USD")
            )
        }
        logResult("transaction ownedByWingify=$owned")
    }

    fun sendScreenHit() = runAction("sendHit(Screen)") { current ->
        logExpect("AB Tasty only — Screen never maps to Wingify trackEvent")
        withContext(Dispatchers.IO) {
            current.sendHit(Screen("QA DualSdk Screen"))
        }
        logResult("Screen hit queued on AB Tasty path")
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Dual SDK E2E",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "AB Tasty + Wingify deferred expose + sendHit→trackEvent QA",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            StatusRow(statusText = statusText, state = statusState)

            if (visitorId.isNotEmpty()) {
                Text(
                    text = "Visitor ID: $visitorId",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { startSdk() },
                    enabled = !sdkStarted && !busy,
                    modifier = Modifier.weight(1f)
                ) { Text("Start SDK") }

                Button(
                    onClick = { createVisitor() },
                    enabled = sdkStarted && !busy,
                    modifier = Modifier.weight(1f)
                ) { Text("Create Visitor") }
            }

            Button(
                onClick = { fetchFlagsOnly() },
                enabled = fetchEnabled && !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("1. Fetch Flags (deferred — no expose)") }

            Text(
                text = "Wingify expose tests ($WINGIFY_FLAG_KEY)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Order: Start → Visitor → 1 → 2/3 → 4 or 5. On-screen: EXPECT/RESULT/PASS/FAIL + key WINGIFY lines",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val actionsEnabled = fetchEnabled && !busy
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { readMultiVarWithoutKey() },
                    enabled = actionsEnabled,
                    modifier = Modifier.weight(1f)
                ) { Text("2. Multi-var ERROR", fontSize = 12.sp) }
                Button(
                    onClick = { readValueNoExpose() },
                    enabled = actionsEnabled,
                    modifier = Modifier.weight(1f)
                ) { Text("3. value(false)", fontSize = 12.sp) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { readValueWithExpose() },
                    enabled = actionsEnabled,
                    modifier = Modifier.weight(1f)
                ) { Text("4. value(true) expose", fontSize = 12.sp) }
                Button(
                    onClick = { callVisitorExposed() },
                    enabled = actionsEnabled,
                    modifier = Modifier.weight(1f)
                ) { Text("5. visitorExposed()", fontSize = 12.sp) }
            }
            Button(
                onClick = { callExposeAll() },
                enabled = actionsEnabled,
                modifier = Modifier.fillMaxWidth()
            ) { Text("6. exposeAll() — all Wingify keys") }

            Button(
                onClick = { readAbTasty() },
                enabled = actionsEnabled,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.tertiary
                )
            ) { Text("7. AB Tasty value($AB_FLAG_KEY) + Activate") }

            HorizontalDivider()

            Text(
                text = "sendHit → trackEvent",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Ownership = WingifyEventKeys (metrics from settings). Wingify-owned → trackEvent only; else AB Tasty.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = { dumpWingifyEventKeys() },
                enabled = sdkStarted && !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("8. Dump Wingify metric keys") }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { sendWingifyOwnedEvent() },
                    enabled = trackEnabled && !busy,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary
                    )
                ) { Text("9. Wingify EVENT", fontSize = 12.sp) }
                Button(
                    onClick = { sendAbOnlyEvent() },
                    enabled = trackEnabled && !busy,
                    modifier = Modifier.weight(1f)
                ) { Text("10. AB-only EVENT", fontSize = 12.sp) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { sendTransactionHit() },
                    enabled = trackEnabled && !busy,
                    modifier = Modifier.weight(1f)
                ) { Text("11. Transaction", fontSize = 12.sp) }
                Button(
                    onClick = { sendScreenHit() },
                    enabled = trackEnabled && !busy,
                    modifier = Modifier.weight(1f)
                ) { Text("12. Screen (AB)", fontSize = 12.sp) }
            }

            HorizontalDivider()

            FlagCard(
                title = "AB Tasty",
                flagKey = AB_FLAG_KEY,
                value = abTastyValue,
                buttonLabel = "AB Checkout",
                buttonColor = abButtonColor,
                enabled = trackEnabled && !busy,
                onClick = { sendTracking("ab_checkout_clicked", "AB Tasty") }
            )

            FlagCard(
                title = "Wingify",
                flagKey = WINGIFY_FLAG_KEY,
                value = wingifyValue,
                buttonLabel = wingifyCta,
                buttonColor = null,
                enabled = trackEnabled && !busy,
                onClick = { sendTracking("click", "Wingify") }
            )

            Button(
                onClick = { sendTracking("e1", "Event e1") },
                enabled = trackEnabled && !busy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary
                )
            ) { Text("Track event e1 (routes by WingifyEventKeys)") }

            Button(
                onClick = { logs.clear() },
                enabled = logs.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Clear logs") }

            HorizontalDivider()

            Text(
                text = "Logs",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp),
                colors = CardDefaults.cardColors(
                    containerColor = Color(0xFF1E1E1E)
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    if (logs.isEmpty()) {
                        Text("No logs yet", color = Color(0xFF888888), fontSize = 12.sp)
                    } else {
                        logs.forEach { line ->
                            Text(
                                text = line,
                                color = logLineColor(line),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun logLineColor(line: String): Color = when {
    line.contains("FAIL:") -> Color(0xFFFF6B6B)
    line.contains("PASS:") -> Color(0xFF69DB7C)
    line.contains("EXPECT:") -> Color(0xFFFFD43B)
    line.contains("RESULT:") -> Color(0xFF74C0FC)
    line.contains("WINGIFY:") -> Color(0xFFB197FC)
    line.contains("========") -> Color(0xFFFFA94D)
    else -> Color(0xFFD4D4D4)
}

@Composable
private fun StatusRow(statusText: String, state: SdkUiState) {
    val dotColor = when (state) {
        SdkUiState.Waiting -> Color(0xFFF5A623)
        SdkUiState.Ready -> Color(0xFF2ECC71)
        SdkUiState.Error -> Color(0xFFE74C3C)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(dotColor, CircleShape)
        )
        Box(modifier = Modifier.width(8.dp))
        Text(text = statusText, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun FlagCard(
    title: String,
    flagKey: String,
    value: String,
    buttonLabel: String,
    buttonColor: Color?,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(
                text = "flag: $flagKey",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "value: $value",
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp
            )
            Button(
                onClick = onClick,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                colors = if (buttonColor != null) {
                    ButtonDefaults.buttonColors(containerColor = buttonColor)
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) {
                Text(buttonLabel)
            }
        }
    }
}

private fun parseCssColor(raw: String?): Color? {
    if (raw.isNullOrBlank()) return null
    val named = mapOf(
        "red" to Color.Red,
        "blue" to Color.Blue,
        "green" to Color.Green,
        "yellow" to Color.Yellow,
        "black" to Color.Black,
        "white" to Color.White,
        "orange" to Color(0xFFFFA500),
        "purple" to Color(0xFF800080),
        "cyan" to Color.Cyan,
        "magenta" to Color.Magenta,
        "gray" to Color.Gray,
        "grey" to Color.Gray
    )
    named[raw.lowercase(Locale.US)]?.let { return it }
    return try {
        val parsed = if (raw.startsWith("#")) raw else "#$raw"
        Color(AndroidColor.parseColor(parsed))
    } catch (_: Exception) {
        null
    }
}

@Preview(showBackground = true)
@Composable
fun DualSdkE2EPreview() {
    FlagshipandroidTheme(dynamicColor = false) {
        DualSdkE2EScreen(application = null)
    }
}
