package com.example.paypulse

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class SpendItem(
    val id: Long,
    val amount: Double,
    val note: String,
    val category: String,
    val upiApp: String,
    val time24: String,
    val date: String
)

enum class UpiChannel(val label: String, val pkg: String?) {
    GPAY("GPAY", "com.google.android.apps.nbu.paisa.user"),
    PHONEPE("PHONEPE", "com.phonepe.app"),
    PAYTM("PAYTM", "net.one97.paytm"),
    BHIM("BHIM", "in.org.npci.upiapp"),
    ANY("ANY UPI", null)
}

private enum class SpendTab(val title: String, val header: String, val icon: ImageVector) {
    PAY("PAY", "PAYPULSE // SCAN", Icons.Rounded.QrCodeScanner),
    LEDGER("LOG", "PAYPULSE // LEDGER", Icons.Rounded.ReceiptLong),
    REPORT("REPORT", "PAYPULSE // REPORT", Icons.Rounded.Assessment)
}

private const val PREFS_NAME = "paypulse_prefs"
private const val KEY_SPENDS = "spends_json"
private const val KEY_BANK_NAME = "bank_name"
private const val KEY_BANK_BAL = "bank_balance"

private fun Context.findLifecycleOwner(): LifecycleOwner? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is LifecycleOwner) return ctx
        ctx = ctx.baseContext
    }
    return ctx as? LifecycleOwner
}

private fun now24h(): String {
    val t = LocalTime.now()
    return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
}

private fun todayIso(): String = LocalDate.now().toString()

private fun autoCategory(text: String): String {
    val s = text.lowercase(Locale.US)
    return when {
        listOf("petrol", "diesel", "fuel", "pump", "hp", "iocl", "bpcl", "shell", "nayara").any { s.contains(it) } -> "FUEL"
        listOf("food", "tea", "coffee", "hotel", "meals", "biriyani", "snacks", "toddy", "pork", "beef", "kappa").any { s.contains(it) } -> "FOOD"
        listOf("grocery", "mart", "rice", "veg", "milk", "store", "provision").any { s.contains(it) } -> "GROCERY"
        listOf("bus", "auto", "cab", "train", "metro", "toll", "parking").any { s.contains(it) } -> "TRAVEL"
        listOf("bill", "recharge", "kseb", "water", "wifi", "gas").any { s.contains(it) } -> "BILLS"
        else -> "OTHER"
    }
}

private fun buildUpiUri(rawQr: String, amount: String): Uri {
    val cleanAmt = amount.trim()
    val trimmed = rawQr.trim()
    if (!trimmed.startsWith("upi://", ignoreCase = true)) {
        return Uri.parse("upi://pay?am=$cleanAmt&cu=INR")
    }
    val uri = Uri.parse(trimmed)
    val b = uri.buildUpon().clearQuery()
    for (p in uri.queryParameterNames) {
        if (p != "am" && p != "cu") {
            uri.getQueryParameter(p)?.let { b.appendQueryParameter(p, it) }
        }
    }
    if (cleanAmt.isNotEmpty()) b.appendQueryParameter("am", cleanAmt)
    b.appendQueryParameter("cu", "INR")
    return b.build()
}

private fun launchUpiApp(context: Context, rawQr: String, amount: String, channel: UpiChannel) {
    val finalUri = buildUpiUri(rawQr, amount)
    val intent = Intent(Intent.ACTION_VIEW, finalUri).apply {
        channel.pkg?.let { setPackage(it) }
    }
    runCatching {
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, finalUri), "Select UPI App"))
        }.onFailure {
            Toast.makeText(context, "No UPI app installed", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun saveSpends(context: Context, list: List<SpendItem>) {
    val arr = JSONArray()
    list.forEach { item ->
        arr.put(JSONObject().apply {
            put("id", item.id)
            put("amount", item.amount)
            put("note", item.note)
            put("category", item.category)
            put("upiApp", item.upiApp)
            put("time24", item.time24)
            put("date", item.date)
        })
    }
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SPENDS, arr.toString())
        .apply()
}

private fun loadSpends(context: Context): List<SpendItem> {
    val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_SPENDS, "[]") ?: "[]"
    return runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(
                    SpendItem(
                        id = o.optLong("id", System.currentTimeMillis() + i),
                        amount = o.optDouble("amount", 0.0),
                        note = o.optString("note", ""),
                        category = o.optString("category", "OTHER"),
                        upiApp = o.optString("upiApp", "GPAY"),
                        time24 = o.optString("time24", "00:00"),
                        date = o.optString("date", todayIso())
                    )
                )
            }
        }
    }.getOrElse { emptyList() }
}

private fun loadBankName(context: Context): String =
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_BANK_NAME, "GPAY BANK") ?: "GPAY BANK"

private fun loadBankBalance(context: Context): Double =
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_BANK_BAL, "0.0")?.toDoubleOrNull() ?: 0.0

private fun saveBank(context: Context, name: String, balance: Double) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_BANK_NAME, name.trim().ifBlank { "GPAY BANK" })
        .putString(KEY_BANK_BAL, balance.toString())
        .apply()
}

private fun buildMonthlyReportText(month: YearMonth, items: List<SpendItem>): String {
    val monthItems = items.filter { it.date.startsWith(month.toString()) }
    val total = monthItems.sumOf { it.amount }
    val grouped = monthItems.groupBy { it.category }
        .mapValues { (_, list) -> list.sumOf { it.amount } }
        .toList()
        .sortedByDescending { it.second }

    return buildString {
        appendLine("PAYPULSE MONTHLY REPORT: $month")
        appendLine("TOTAL SPENT: INR ${String.format(Locale.US, "%.2f", total)}")
        appendLine("TRANSACTIONS: ${monthItems.size}")
        appendLine("---")
        if (grouped.isEmpty()) {
            appendLine("No transactions for $month")
        } else {
            grouped.forEach { (cat, sum) ->
                val pct = if (total > 0.0) (sum / total) * 100.0 else 0.0
                appendLine("$cat: INR ${String.format(Locale.US, "%.2f", sum)} (${String.format(Locale.US, "%.1f", pct)}%)")
            }
        }
    }.trim()
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
private fun processImageProxy(
    scanner: BarcodeScanner,
    imageProxy: ImageProxy,
    onQrDetected: (String) -> Unit
) {
    val mediaImage = imageProxy.image
    if (mediaImage != null) {
        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        scanner.process(inputImage)
            .addOnSuccessListener { barcodes ->
                val raw = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                if (raw != null) {
                    onQrDetected(raw)
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    } else {
        imageProxy.close()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PayPulseApp()
        }
    }
}

@Composable
private fun PayPulseApp() {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(SpendTab.PAY) }
    var spends by remember { mutableStateOf(loadSpends(context)) }
    var bankName by remember { mutableStateOf(loadBankName(context)) }
    var bankBalance by remember { mutableStateOf(loadBankBalance(context)) }
    var clock by remember { mutableStateOf(now24h()) }
    var scannedQr by remember { mutableStateOf("") }
    var scannedAmount by remember { mutableStateOf("") }
    var scannedNote by remember { mutableStateOf("") }
    var showScanner by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showScanner = true
        } else {
            Toast.makeText(context, "Camera permission required to scan QR", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            clock = now24h()
            delay(10_000)
        }
    }

    val bgDark = Color(0xFF07090F)
    val glassCard = Color(0xFF121726).copy(alpha = 0.84f)
    val recessed = Color(0xFF0A0E18)
    val rimBorder = Color(0xFF2B3550)
    val accentCyan = Color(0xFF38BDF8)
    val textMain = Color(0xFFF8FAFC)
    val textMuted = Color(0xFF94A3B8)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgDark)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1D4ED8).copy(alpha = 0.28f), Color.Transparent),
                    center = Offset(size.width * 0.18f, size.height * 0.14f),
                    radius = size.width * 0.72f
                ),
                center = Offset(size.width * 0.18f, size.height * 0.14f),
                radius = size.width * 0.72f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0EA5E9).copy(alpha = 0.18f), Color.Transparent),
                    center = Offset(size.width * 0.85f, size.height * 0.82f),
                    radius = size.width * 0.75f
                ),
                center = Offset(size.width * 0.85f, size.height * 0.82f),
                radius = size.width * 0.75f
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tab.header,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp,
                    color = textMain
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(glassCard)
                        .border(1.dp, rimBorder, CircleShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = clock,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = accentCyan
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (tab) {
                    SpendTab.PAY -> PayScreen(
                        context = context,
                        bankName = bankName,
                        bankBalance = bankBalance,
                        onSaveBank = { newName, newBal ->
                            bankName = newName
                            bankBalance = newBal
                            saveBank(context, newName, newBal)
                        },
                        scannedQr = scannedQr,
                        onQrChange = { scannedQr = it },
                        amountInput = scannedAmount,
                        onAmountChange = { scannedAmount = it },
                        noteInput = scannedNote,
                        onNoteChange = { scannedNote = it },
                        onOpenScanner = {
                            val hasPermission = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.CAMERA
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasPermission) {
                                showScanner = true
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                        nowTime24 = clock,
                        todayDate = todayIso(),
                        glassCard = glassCard,
                        recessed = recessed,
                        rimBorder = rimBorder,
                        accent = accentCyan,
                        textMain = textMain,
                        textMuted = textMuted,
                        onAutoRecord = { item ->
                            val updatedList = listOf(item) + spends
                            spends = updatedList
                            saveSpends(context, updatedList)

                            val updatedBal = (bankBalance - item.amount).coerceAtLeast(0.0)
                            bankBalance = updatedBal
                            saveBank(context, bankName, updatedBal)
                        }
                    )

                    SpendTab.LEDGER -> LedgerScreen(
                        spends = spends,
                        glassCard = glassCard,
                        recessed = recessed,
                        rimBorder = rimBorder,
                        accent = accentCyan,
                        textMain = textMain,
                        textMuted = textMuted,
                        onDelete = { target ->
                            val updated = spends.filterNot { it.id == target.id }
                            spends = updated
                            saveSpends(context, updated)
                        }
                    )

                    SpendTab.REPORT -> ReportScreen(
                        context = context,
                        spends = spends,
                        glassCard = glassCard,
                        recessed = recessed,
                        rimBorder = rimBorder,
                        accent = accentCyan,
                        textMain = textMain,
                        textMuted = textMuted
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .fillMaxWidth()
                .clip(CircleShape)
                .background(Color(0xFF0E1320).copy(alpha = 0.92f))
                .border(1.dp, rimBorder, CircleShape)
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SpendTab.entries.forEach { item ->
                val active = item == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(if (active) accentCyan else Color.Transparent)
                        .clickable { tab = item },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.title,
                            tint = if (active) Color(0xFF041018) else textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = item.title,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = if (active) Color(0xFF041018) else textMuted
                        )
                    }
                }
            }
        }

        if (showScanner) {
            QrScannerOverlay(
                accent = accentCyan,
                rimBorder = rimBorder,
                onQrScanned = { rawQr ->
                    scannedQr = rawQr
                    runCatching {
                        val uri = Uri.parse(rawQr)
                        val payeeName = uri.getQueryParameter("pn")?.trim().orEmpty()
                        val amountParam = uri.getQueryParameter("am")?.trim().orEmpty()
                        if (payeeName.isNotEmpty() && scannedNote.isBlank()) {
                            scannedNote = payeeName
                        }
                        if (amountParam.isNotEmpty() && scannedAmount.isBlank()) {
                            scannedAmount = amountParam
                        }
                    }
                    showScanner = false
                    Toast.makeText(context, "QR Scanned", Toast.LENGTH_SHORT).show()
                },
                onClose = { showScanner = false }
            )
        }
    }
}

@Composable
private fun QrScannerOverlay(
    accent: Color,
    rimBorder: Color,
    onQrScanned: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = remember(context) { context.findLifecycleOwner() }
    val detected = remember { AtomicBoolean(false) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(options)
    }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var providerRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var torchOn by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { providerRef?.unbindAll() }
            runCatching { scanner.close() }
            runCatching { cameraExecutor.shutdown() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    runCatching {
                        val cameraProvider = cameraProviderFuture.get()
                        providerRef = cameraProvider

                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }

                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also { imageAnalysis ->
                                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                    if (detected.get()) {
                                        imageProxy.close()
                                    } else {
                                        processImageProxy(scanner, imageProxy) { raw ->
                                            if (detected.compareAndSet(false, true)) {
                                                ContextCompat.getMainExecutor(ctx).execute {
                                                    onQrScanned(raw)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                        cameraProvider.unbindAll()
                        if (lifecycleOwner != null) {
                            cameraRef = cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis
                            )
                        }
                    }.onFailure {
                        ContextCompat.getMainExecutor(ctx).execute {
                            Toast.makeText(ctx, "Camera error: ${it.message}", Toast.LENGTH_SHORT).show()
                            onClose()
                        }
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            }
        )

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(250.dp)
                .border(2.dp, accent, RoundedCornerShape(24.dp))
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xCC0E1320))
                    .border(1.dp, rimBorder, CircleShape)
                    .clickable {
                        torchOn = !torchOn
                        cameraRef?.cameraControl?.enableTorch(torchOn)
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (torchOn) "FLASH ON" else "FLASH OFF",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = if (torchOn) accent else Color.White
                )
            }

            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xCC0E1320))
                    .border(1.dp, rimBorder, CircleShape)
                    .clickable { onClose() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "CLOSE",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = Color(0xFFF87171)
                )
            }
        }

        Text(
            text = "ALIGN UPI QR CODE INSIDE FRAME",
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 36.dp)
                .clip(CircleShape)
                .background(Color(0xCC0E1320))
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun PayScreen(
    context: Context,
    bankName: String,
    bankBalance: Double,
    onSaveBank: (String, Double) -> Unit,
    scannedQr: String,
    onQrChange: (String) -> Unit,
    amountInput: String,
    onAmountChange: (String) -> Unit,
    noteInput: String,
    onNoteChange: (String) -> Unit,
    onOpenScanner: () -> Unit,
    nowTime24: String,
    todayDate: String,
    glassCard: Color,
    recessed: Color,
    rimBorder: Color,
    accent: Color,
    textMain: Color,
    textMuted: Color,
    onAutoRecord: (SpendItem) -> Unit
) {
    var editingBank by remember { mutableStateOf(false) }
    var bankNameInput by remember(bankName) { mutableStateOf(bankName) }
    var bankBalInput by remember(bankBalance) { mutableStateOf(if (bankBalance == 0.0) "" else bankBalance.toString()) }

    var category by remember { mutableStateOf("OTHER") }
    var manualCat by remember { mutableStateOf(false) }

    val categories = listOf("FUEL", "FOOD", "GROCERY", "TRAVEL", "BILLS", "OTHER")

    LaunchedEffect(scannedQr, noteInput, manualCat) {
        if (!manualCat) {
            category = autoCategory("$scannedQr $noteInput")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(22.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = bankName.uppercase(Locale.US),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.5.sp,
                    color = textMuted
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(recessed)
                        .border(1.dp, rimBorder, RoundedCornerShape(10.dp))
                        .clickable { editingBank = !editingBank }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (editingBank) "CLOSE" else "EDIT BAL",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = accent
                    )
                }
            }
            Text(
                text = "₹${String.format(Locale.US, "%.2f", bankBalance)}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 22.sp,
                color = textMain
            )
            if (editingBank) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(recessed)
                        .border(1.dp, rimBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    BasicTextField(
                        value = bankNameInput,
                        onValueChange = { bankNameInput = it },
                        singleLine = true,
                        textStyle = TextStyle(color = textMain, fontSize = 13.sp),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(recessed)
                        .border(1.dp, rimBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    BasicTextField(
                        value = bankBalInput,
                        onValueChange = { bankBalInput = it },
                        singleLine = true,
                        textStyle = TextStyle(color = textMain, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent)
                        .clickable {
                            val parsed = bankBalInput.trim().toDoubleOrNull() ?: bankBalance
                            onSaveBank(bankNameInput, parsed)
                            editingBank = false
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "SAVE BALANCE",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 11.sp,
                        color = Color(0xFF041018)
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(22.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "1. QR URI / SCANNER",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.5.sp,
                    color = textMuted
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent)
                        .clickable { onOpenScanner() }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "Scan QR",
                            tint = Color(0xFF041018),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "SCAN QR",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 10.5.sp,
                            color = Color(0xFF041018)
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(recessed)
                    .border(1.dp, rimBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                BasicTextField(
                    value = scannedQr,
                    onValueChange = onQrChange,
                    singleLine = true,
                    textStyle = TextStyle(color = textMain, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(22.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "2. AMOUNT & CATEGORY",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                color = textMuted
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(recessed)
                    .border(1.dp, rimBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 13.dp, vertical = 12.dp)
            ) {
                BasicTextField(
                    value = amountInput,
                    onValueChange = onAmountChange,
                    singleLine = true,
                    textStyle = TextStyle(color = textMain, fontSize = 16.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(recessed)
                    .border(1.dp, rimBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 13.dp, vertical = 12.dp)
            ) {
                BasicTextField(
                    value = noteInput,
                    onValueChange = onNoteChange,
                    singleLine = true,
                    textStyle = TextStyle(color = textMain, fontSize = 14.sp),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(categories) { cat ->
                    val selected = cat == category
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) accent else recessed)
                            .border(1.dp, if (selected) accent else rimBorder, CircleShape)
                            .clickable {
                                category = cat
                                manualCat = true
                            }
                            .padding(horizontal = 13.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = cat,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = if (selected) Color(0xFF041018) else textMuted
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(22.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "3. UPI APPS (AUTO RECORD & UPDATE BAL)",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                color = textMuted
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(UpiChannel.entries) { ch ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(recessed)
                            .border(1.dp, rimBorder, CircleShape)
                            .clickable {
                                val amt = amountInput.trim().toDoubleOrNull()
                                if (amt == null || amt <= 0.0) {
                                    Toast.makeText(context, "Enter amount first", Toast.LENGTH_SHORT).show()
                                    return@clickable
                                }
                                val item = SpendItem(
                                    id = System.currentTimeMillis(),
                                    amount = amt,
                                    note = noteInput.trim().ifBlank { "UPI Spend" },
                                    category = category,
                                    upiApp = ch.label,
                                    time24 = nowTime24,
                                    date = todayDate
                                )
                                onAutoRecord(item)
                                launchUpiApp(context, scannedQr, amountInput, ch)
                                onAmountChange("")
                                onNoteChange("")
                                manualCat = false
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = ch.label,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = textMain
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerScreen(
    spends: List<SpendItem>,
    glassCard: Color,
    recessed: Color,
    rimBorder: Color,
    accent: Color,
    textMain: Color,
    textMuted: Color,
    onDelete: (SpendItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (spends.isEmpty()) {
            item {
                Text(
                    text = "NO TRANSACTIONS YET",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = textMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp)
                )
            }
        } else {
            items(spends, key = { it.id }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(glassCard)
                        .border(1.dp, rimBorder, RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "₹${String.format(Locale.US, "%.2f", item.amount)} • ${item.category}",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.sp,
                            color = accent
                        )
                        Text(text = item.note, fontSize = 13.sp, color = textMain)
                        Text(
                            text = "${item.date} | ${item.time24} | ${item.upiApp}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = textMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(recessed)
                            .border(1.dp, rimBorder, CircleShape)
                            .clickable { onDelete(item) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "DEL",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = Color(0xFFF87171)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportScreen(
    context: Context,
    spends: List<SpendItem>,
    glassCard: Color,
    recessed: Color,
    rimBorder: Color,
    accent: Color,
    textMain: Color,
    textMuted: Color
) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    val monthItems = remember(spends, month) { spends.filter { it.date.startsWith(month.toString()) } }
    val total = remember(monthItems) { monthItems.sumOf { it.amount } }
    val byCat = remember(monthItems) {
        monthItems.groupBy { it.category }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
            .toList()
            .sortedByDescending { it.second }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(20.dp))
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(recessed)
                    .border(1.dp, rimBorder, CircleShape)
                    .clickable { month = month.minusMonths(1) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text("PREV", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = textMain)
            }
            Text(
                text = month.toString(),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 15.sp,
                color = accent
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(recessed)
                    .border(1.dp, rimBorder, CircleShape)
                    .clickable { month = month.plusMonths(1) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text("NEXT", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = textMain)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "MONTH END TOTAL",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                color = textMuted
            )
            Text(
                text = "₹${String.format(Locale.US, "%.2f", total)}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 24.sp,
                color = textMain
            )
            Text(
                text = "${monthItems.size} transaction(s)",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = textMuted
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(glassCard)
                .border(1.dp, rimBorder, RoundedCornerShape(20.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "CATEGORY BREAKDOWN",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.5.sp,
                color = textMuted
            )
            if (byCat.isEmpty()) {
                Text("No records for $month", fontSize = 13.sp, color = textMuted)
            } else {
                byCat.forEach { (cat, sum) ->
                    val pct = if (total > 0.0) (sum / total) * 100.0 else 0.0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(recessed)
                            .border(1.dp, rimBorder.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(cat, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp, color = textMain)
                        Text(
                            text = "₹${String.format(Locale.US, "%.2f", sum)} (${String.format(Locale.US, "%.1f", pct)}%)",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = accent
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(accent)
                .clickable {
                    val text = buildMonthlyReportText(month, spends)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share Monthly Report"))
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "SHARE MONTH REPORT",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 12.sp,
                color = Color(0xFF041018)
            )
        }
    }
}
