package com.example.paypulse

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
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
    GPAY("GPay", "com.google.android.apps.nbu.paisa.user"),
    PHONEPE("PhonePe", "com.phonepe.app"),
    PAYTM("Paytm", "net.one97.paytm"),
    BHIM("BHIM", "in.org.npci.upiapp"),
    AMAZON_PAY("Amazon Pay", "in.amazon.mShop.android.shopping"),
    MORE("More", null)
}

private enum class SpendTab(val title: String, val icon: ImageVector) {
    PAY("Pay", Icons.Rounded.QrCodeScanner),
    HISTORY("History", Icons.Rounded.ReceiptLong),
    REPORT("Report", Icons.Rounded.BarChart)
}

private data class CategoryDef(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val tint: Color
)

private val PrimaryCategories = listOf(
    CategoryDef("FUEL", "Fuel", Icons.Rounded.Bolt, Color(0xFFF59E0B)),
    CategoryDef("FOOD", "Food", Icons.Rounded.Restaurant, Color(0xFFC084FC)),
    CategoryDef("GROCERY", "Grocery", Icons.Rounded.ShoppingCart, Color(0xFF22C55E)),
    CategoryDef("TRAVEL", "Travel", Icons.Rounded.Flight, Color(0xFF38BDF8))
)

private val ExtraCategories = listOf("BILLS", "SHOPPING", "MEDICAL", "OTHER")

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
        listOf("medical", "pharmacy", "clinic", "hospital").any { s.contains(it) } -> "MEDICAL"
        else -> "OTHER"
    }
}

private fun extractUpiId(rawQr: String): String {
    val trimmed = rawQr.trim()
    if (trimmed.isBlank()) return ""
    if (trimmed.startsWith("upi://", ignoreCase = true)) {
        return runCatching { Uri.parse(trimmed).getQueryParameter("pa")?.trim().orEmpty() }.getOrDefault("")
    }
    return if (trimmed.contains("@")) trimmed else ""
}

private fun extractPayeeName(rawQr: String): String {
    val trimmed = rawQr.trim()
    if (!trimmed.startsWith("upi://", ignoreCase = true)) return ""
    return runCatching { Uri.parse(trimmed).getQueryParameter("pn")?.trim().orEmpty() }.getOrDefault("")
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun launchUpiSafe(context: Context, rawQr: String, amount: Double, channel: UpiChannel) {
    val upiId = extractUpiId(rawQr)
    if (upiId.isNotBlank()) {
        copyToClipboard(context, "UPI ID", upiId)
    }

    // Safe launch for specific apps: avoids GPay's false "UPI limit reached" intent block
    if (channel.pkg != null) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(channel.pkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                context.startActivity(launchIntent)
                val msg = if (upiId.isNotBlank()) {
                    "UPI ID copied ($upiId) — paste in ${channel.label}"
                } else {
                    "Opening ${channel.label}"
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(context, "Could not open ${channel.label}", Toast.LENGTH_SHORT).show()
            }
            return
        } else {
            Toast.makeText(context, "${channel.label} not installed", Toast.LENGTH_SHORT).show()
        }
    }

    // "More" or fallback: send unmodified scanned QR URI (preserves merchant signatures)
    val trimmed = rawQr.trim()
    val formattedAmt = String.format(Locale.US, "%.2f", amount)
    val uri = if (trimmed.startsWith("upi://", ignoreCase = true)) {
        Uri.parse(trimmed)
    } else if (upiId.isNotBlank()) {
        Uri.parse("upi://pay?pa=${Uri.encode(upiId)}&am=$formattedAmt&cu=INR")
    } else {
        Uri.parse("upi://pay?am=$formattedAmt&cu=INR")
    }

    runCatching {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay with UPI"))
    }.onFailure {
        Toast.makeText(context, "No UPI app available", Toast.LENGTH_SHORT).show()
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
                        upiApp = o.optString("upiApp", "GPay"),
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
        .getString(KEY_BANK_NAME, "PayPulse Balance") ?: "PayPulse Balance"

private fun loadBankBalance(context: Context): Double =
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_BANK_BAL, "0.0")?.toDoubleOrNull() ?: 0.0

private fun saveBank(context: Context, name: String, balance: Double) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_BANK_NAME, name.trim().ifBlank { "PayPulse Balance" })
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

private fun scanQrFromUri(
    context: Context,
    uri: Uri,
    onResult: (String) -> Unit,
    onEmpty: () -> Unit,
    onError: (String) -> Unit
) {
    val inputImage = runCatching { InputImage.fromFilePath(context, uri) }.getOrElse {
        onError(it.message ?: "Unable to open image")
        return
    }
    val options = BarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
        .build()
    val scanner = BarcodeScanning.getClient(options)
    scanner.process(inputImage)
        .addOnSuccessListener { barcodes ->
            val raw = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
            if (raw != null) {
                onResult(raw)
            } else {
                onEmpty()
            }
        }
        .addOnFailureListener { e ->
            onError(e.message ?: "QR scan failed")
        }
        .addOnCompleteListener {
            runCatching { scanner.close() }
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
    var scannedQr by remember { mutableStateOf("") }
    var amountInput by remember { mutableStateOf("") }
    var noteInput by remember { mutableStateOf("") }
    var showScanner by remember { mutableStateOf(false) }
    var showAddMoneyDialog by remember { mutableStateOf(false) }

    val applyQrResult: (String) -> Unit = { rawQr ->
        scannedQr = rawQr
        runCatching {
            val uri = Uri.parse(rawQr)
            val payeeName = uri.getQueryParameter("pn")?.trim().orEmpty()
            val amountParam = uri.getQueryParameter("am")?.trim().orEmpty()
            if (payeeName.isNotEmpty()) {
                noteInput = payeeName
            }
            if (amountParam.isNotEmpty() && amountInput.isBlank()) {
                amountInput = amountParam
            }
        }
        showScanner = false
        Toast.makeText(context, "QR Scanned", Toast.LENGTH_SHORT).show()
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showScanner = true
        } else {
            Toast.makeText(context, "Camera permission required to scan QR", Toast.LENGTH_SHORT).show()
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scanQrFromUri(
                context = context,
                uri = uri,
                onResult = { rawQr -> applyQrResult(rawQr) },
                onEmpty = {
                    Toast.makeText(context, "No QR code found in image", Toast.LENGTH_SHORT).show()
                },
                onError = { msg ->
                    Toast.makeText(context, "Gallery scan error: $msg", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    val openGalleryPicker: () -> Unit = {
        galleryLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    val openLiveScanner: () -> Unit = {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            showScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF04060D))
    ) {
        PayPulseAmbientBackground()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            PayPulseTopBar(
                hasUnread = spends.isNotEmpty(),
                onNotificationClick = { tab = SpendTab.HISTORY },
                onProfileClick = { showAddMoneyDialog = true }
            )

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
                        scannedQr = scannedQr,
                        onClearQr = { scannedQr = "" },
                        amountInput = amountInput,
                        onAmountChange = { amountInput = it },
                        noteInput = noteInput,
                        onNoteChange = { noteInput = it },
                        onOpenAddMoney = { showAddMoneyDialog = true },
                        onOpenScanner = openLiveScanner,
                        onOpenGallery = openGalleryPicker,
                        onAutoRecord = { item ->
                            val updatedList = listOf(item) + spends
                            spends = updatedList
                            saveSpends(context, updatedList)

                            val updatedBal = (bankBalance - item.amount).coerceAtLeast(0.0)
                            bankBalance = updatedBal
                            saveBank(context, bankName, updatedBal)
                        }
                    )

                    SpendTab.HISTORY -> HistoryScreen(
                        spends = spends,
                        onDelete = { target ->
                            val updated = spends.filterNot { it.id == target.id }
                            spends = updated
                            saveSpends(context, updated)

                            val refunded = bankBalance + target.amount
                            bankBalance = refunded
                            saveBank(context, bankName, refunded)
                            Toast.makeText(
                                context,
                                "Deleted & refunded ₹${String.format(Locale.US, "%.2f", target.amount)}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )

                    SpendTab.REPORT -> ReportScreen(
                        context = context,
                        spends = spends
                    )
                }
            }
        }

        PayPulseBottomNav(
            currentTab = tab,
            onSelect = { tab = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
        )

        if (showAddMoneyDialog) {
            AddMoneyDialog(
                currentBankName = bankName,
                currentBalance = bankBalance,
                onDismiss = { showAddMoneyDialog = false },
                onAddFunds = { addAmt ->
                    val newBal = bankBalance + addAmt
                    bankBalance = newBal
                    saveBank(context, bankName, newBal)
                    showAddMoneyDialog = false
                    Toast.makeText(
                        context,
                        "Added ₹${String.format(Locale.US, "%.2f", addAmt)}",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onSetExact = { newName, exactBal ->
                    bankName = newName.trim().ifBlank { "PayPulse Balance" }
                    bankBalance = exactBal
                    saveBank(context, bankName, exactBal)
                    showAddMoneyDialog = false
                    Toast.makeText(context, "Balance updated", Toast.LENGTH_SHORT).show()
                }
            )
        }

        if (showScanner) {
            QrScannerOverlay(
                onQrScanned = { rawQr -> applyQrResult(rawQr) },
                onOpenGallery = openGalleryPicker,
                onClose = { showScanner = false }
            )
        }
    }
}

@Composable
private fun PayPulseAmbientBackground() {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        // Top-right deep blue radial wash
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF1D4ED8).copy(alpha = 0.34f),
                    Color(0xFF0EA5E9).copy(alpha = 0.14f),
                    Color.Transparent
                ),
                center = Offset(w * 0.92f, h * 0.17f),
                radius = w * 0.85f
            ),
            center = Offset(w * 0.92f, h * 0.17f),
            radius = w * 0.85f
        )

        // Sweeping glowing blue wave ribbon (top-right behind balance card)
        val waveGlow = Path().apply {
            moveTo(w * 1.05f, h * 0.11f)
            cubicTo(w * 0.78f, h * 0.13f, w * 0.65f, h * 0.24f, w * 0.45f, h * 0.31f)
        }
        drawPath(
            path = waveGlow,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF38BDF8).copy(alpha = 0.0f),
                    Color(0xFF60A5FA).copy(alpha = 0.55f),
                    Color(0xFF2563EB).copy(alpha = 0.35f)
                ),
                start = Offset(w * 0.45f, h * 0.31f),
                end = Offset(w, h * 0.12f)
            ),
            style = Stroke(width = 34.dp.toPx(), cap = StrokeCap.Round)
        )
        drawPath(
            path = waveGlow,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    Color(0xFFBAE6FD).copy(alpha = 0.85f),
                    Color(0xFF38BDF8).copy(alpha = 0.45f)
                ),
                start = Offset(w * 0.45f, h * 0.31f),
                end = Offset(w, h * 0.12f)
            ),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )

        // Bottom-right subtle blue arc glow behind bottom nav
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF2563EB).copy(alpha = 0.28f),
                    Color(0xFF0EA5E9).copy(alpha = 0.10f),
                    Color.Transparent
                ),
                center = Offset(w * 0.86f, h * 0.93f),
                radius = w * 0.68f
            ),
            center = Offset(w * 0.86f, h * 0.93f),
            radius = w * 0.68f
        )

        val bottomWave = Path().apply {
            moveTo(w * 0.55f, h * 0.92f)
            cubicTo(w * 0.72f, h * 0.88f, w * 0.88f, h * 0.88f, w * 1.05f, h * 0.87f)
        }
        drawPath(
            path = bottomWave,
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    Color(0xFF38BDF8).copy(alpha = 0.45f),
                    Color(0xFF1D4ED8).copy(alpha = 0.35f)
                )
            ),
            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
private fun PayPulseLogoMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = w * 0.24f

        val pPath = Path().apply {
            moveTo(w * 0.28f, h * 0.86f)
            lineTo(w * 0.28f, h * 0.50f)
            cubicTo(w * 0.28f, h * 0.44f, w * 0.34f, h * 0.42f, w * 0.46f, h * 0.42f)
            lineTo(w * 0.60f, h * 0.42f)
            cubicTo(w * 0.82f, h * 0.42f, w * 0.86f, h * 0.16f, w * 0.58f, h * 0.16f)
            lineTo(w * 0.32f, h * 0.16f)
        }

        drawPath(
            path = pPath,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF6366F1),
                    Color(0xFF3B82F6),
                    Color(0xFF38BDF8)
                ),
                start = Offset(0f, h),
                end = Offset(w, 0f)
            ),
            style = Stroke(
                width = strokeW,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
private fun PayPulseTopBar(
    hasUnread: Boolean,
    onNotificationClick: () -> Unit,
    onProfileClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PayPulseLogoMark(modifier = Modifier.size(38.dp))
            Column {
                Text(
                    text = "PayPulse",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFF8FAFC),
                    letterSpacing = (-0.3).sp
                )
                Text(
                    text = "PAY  •  SCAN  •  MANAGE",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF8E99AD),
                    letterSpacing = 1.6.sp
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF101522).copy(alpha = 0.85f))
                    .border(1.dp, Color(0xFF283248), CircleShape)
                    .clickable { onNotificationClick() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Notifications,
                    contentDescription = "Notifications",
                    tint = Color(0xFFE2E8F0),
                    modifier = Modifier.size(20.dp)
                )
                if (hasUnread) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 7.dp, end = 7.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEF4444))
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF141A29).copy(alpha = 0.90f))
                    .border(1.dp, Color(0xFF2B354C), CircleShape)
                    .clickable { onProfileClick() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "S",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFE2E8F0)
                )
            }
        }
    }
}

@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF121826).copy(alpha = 0.78f),
                        Color(0xFF0A0E18).copy(alpha = 0.88f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.16f),
                        Color(0xFF38BDF8).copy(alpha = 0.12f),
                        Color.White.copy(alpha = 0.05f)
                    )
                ),
                shape = shape
            )
            .padding(16.dp),
        content = content
    )
}

@Composable
private fun PayScreen(
    context: Context,
    bankName: String,
    bankBalance: Double,
    scannedQr: String,
    onClearQr: () -> Unit,
    amountInput: String,
    onAmountChange: (String) -> Unit,
    noteInput: String,
    onNoteChange: (String) -> Unit,
    onOpenAddMoney: () -> Unit,
    onOpenScanner: () -> Unit,
    onOpenGallery: () -> Unit,
    onAutoRecord: (SpendItem) -> Unit
) {
    var category by remember { mutableStateOf("FUEL") }
    var manualCat by remember { mutableStateOf(false) }
    var showMoreCategories by remember { mutableStateOf(false) }

    val scannedPayee = remember(scannedQr) { extractPayeeName(scannedQr) }
    val scannedUpiId = remember(scannedQr) { extractUpiId(scannedQr) }

    LaunchedEffect(scannedQr, noteInput, manualCat) {
        if (!manualCat && (scannedQr.isNotBlank() || noteInput.isNotBlank())) {
            category = autoCategory("$scannedQr $noteInput")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Tagline
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                text = "Make Payments",
                fontSize = 28.sp,
                fontWeight = FontWeight.Normal,
                color = Color(0xFFF1F5F9),
                lineHeight = 32.sp
            )
            Text(
                text = "Smarter",
                style = TextStyle(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFF67E8F9),
                            Color(0xFF38BDF8),
                            Color(0xFF3B82F6)
                        )
                    ),
                    fontSize = 31.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 35.sp
                )
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Fast. Secure. Effortless.",
                fontSize = 13.5.sp,
                color = Color(0xFF8B95A8)
            )
        }

        // Card 1: PayPulse Balance
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF151C2E))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccountBalanceWallet,
                            contentDescription = "Balance",
                            tint = Color(0xFF4F8BFF),
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column {
                        Text(
                            text = bankName,
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "₹${String.format(Locale.US, "%.2f", bankBalance)}",
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xFF3B82F6), Color(0xFF38BDF8))
                            )
                        )
                        .border(1.dp, Color(0xFF93C5FD).copy(alpha = 0.5f), CircleShape)
                        .clickable { onOpenAddMoney() }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Add Money +",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }

        // Card 2: 1. QR / UPI Scanner
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF131B2E))
                            .border(1.dp, Color(0xFF2B3B5C), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "QR Scanner",
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "1. QR / UPI Scanner",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFF8FAFC)
                        )
                        Text(
                            text = when {
                                scannedPayee.isNotBlank() -> scannedPayee
                                scannedUpiId.isNotBlank() -> scannedUpiId
                                else -> "Scan any UPI QR"
                            },
                            fontSize = 11.5.sp,
                            color = if (scannedQr.isNotBlank()) Color(0xFF38BDF8) else Color(0xFF8B95A8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xFF67E8F9), Color(0xFF3B82F6))
                            )
                        )
                        .clickable { onOpenScanner() }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "Scan QR",
                            tint = Color(0xFF04101C),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Scan QR",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF04101C)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Glowing Scanner Preview Box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(114.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF060A13))
                    .border(1.dp, Color(0xFF1F2B42), RoundedCornerShape(18.dp))
                    .clickable { onOpenScanner() }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height * 0.44f
                    val boxW = 148.dp.toPx()
                    val boxH = 58.dp.toPx()
                    val left = cx - boxW / 2f
                    val right = cx + boxW / 2f
                    val top = cy - boxH / 2f
                    val bottom = cy + boxH / 2f
                    val arm = 16.dp.toPx()
                    val rad = 10.dp.toPx()
                    val bracketColor = Color(0xFF60A5FA).copy(alpha = 0.85f)
                    val bracketStroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)

                    // Top-Left bracket
                    drawPath(
                        Path().apply {
                            moveTo(left, top + arm)
                            lineTo(left, top + rad)
                            quadraticTo(left, top, left + rad, top)
                            lineTo(left + arm, top)
                        },
                        color = bracketColor,
                        style = bracketStroke
                    )
                    // Top-Right bracket
                    drawPath(
                        Path().apply {
                            moveTo(right - arm, top)
                            lineTo(right - rad, top)
                            quadraticTo(right, top, right, top + rad)
                            lineTo(right, top + arm)
                        },
                        color = bracketColor,
                        style = bracketStroke
                    )
                    // Bottom-Left bracket
                    drawPath(
                        Path().apply {
                            moveTo(left, bottom - arm)
                            lineTo(left, bottom - rad)
                            quadraticTo(left, bottom, left + rad, bottom)
                            lineTo(left + arm, bottom)
                        },
                        color = bracketColor,
                        style = bracketStroke
                    )
                    // Bottom-Right bracket
                    drawPath(
                        Path().apply {
                            moveTo(right - arm, bottom)
                            lineTo(right - rad, bottom)
                            quadraticTo(right, bottom, right, bottom - rad)
                            lineTo(right, bottom - arm)
                        },
                        color = bracketColor,
                        style = bracketStroke
                    )

                    // Soft radial cyan glow at center of laser line
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF38BDF8).copy(alpha = 0.45f),
                                Color(0xFF2563EB).copy(alpha = 0.14f),
                                Color.Transparent
                            ),
                            center = Offset(cx, cy),
                            radius = 56.dp.toPx()
                        ),
                        center = Offset(cx, cy),
                        radius = 56.dp.toPx()
                    )

                    // Horizontal glowing laser beam
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFF38BDF8).copy(alpha = 0.9f),
                                Color(0xFFE0F2FE),
                                Color(0xFF38BDF8).copy(alpha = 0.9f),
                                Color.Transparent
                            ),
                            startX = left - 18.dp.toPx(),
                            endX = right + 18.dp.toPx()
                        ),
                        start = Offset(left - 18.dp.toPx(), cy),
                        end = Offset(right + 18.dp.toPx(), cy),
                        strokeWidth = 2.dp.toPx()
                    )
                }

                // Subtle 1-tap Gallery icon in top-right of viewfinder
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF101829).copy(alpha = 0.9f))
                        .border(1.dp, Color(0xFF283754), CircleShape)
                        .clickable { onOpenGallery() }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = "Gallery QR",
                            tint = Color(0xFF60A5FA),
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "Gallery",
                            fontSize = 9.5.sp,
                            color = Color(0xFFCBD5E1)
                        )
                    }
                }

                if (scannedQr.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1F1218).copy(alpha = 0.9f))
                            .border(1.dp, Color(0xFF7F1D1D), CircleShape)
                            .clickable { onClearQr() }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "Clear",
                            fontSize = 9.5.sp,
                            color = Color(0xFFFCA5A5)
                        )
                    }
                }

                Text(
                    text = if (scannedUpiId.isNotBlank()) {
                        "Ready: $scannedUpiId"
                    } else {
                        "Point camera at any QR code"
                    },
                    fontSize = 11.5.sp,
                    color = if (scannedUpiId.isNotBlank()) Color(0xFF7DD3FC) else Color(0xFF8B95A8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }
        }

        // Card 3: 2. Amount & Category
        GlassCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.LocalOffer,
                    contentDescription = "Amount and Category",
                    tint = Color(0xFFCBD5E1),
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = "2. Amount & Category",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFE2E8F0)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Amount Input Field
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF070B14))
                    .border(1.dp, Color(0xFF232D42), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "₹",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFE2E8F0)
                )
                Box(modifier = Modifier.weight(1f)) {
                    BasicTextField(
                        value = amountInput,
                        onValueChange = { raw ->
                            val filtered = raw.filter { it.isDigit() || it == '.' }
                            if (filtered.count { it == '.' } <= 1) {
                                onAmountChange(filtered)
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        cursorBrush = SolidColor(Color(0xFF38BDF8)),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .border(1.dp, Color(0xFF475569), CircleShape)
                        .clickable { onAmountChange("") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear amount",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 5 Category Tiles Row (Fuel, Food, Grocery, Travel, More)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PrimaryCategories.forEach { item ->
                    val selected = category == item.key
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .height(66.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (selected) Color(0xFF132238) else Color(0xFF0A0F1B)
                            )
                            .border(
                                width = if (selected) 1.3.dp else 1.dp,
                                color = if (selected) Color(0xFF38BDF8) else Color(0xFF202A3E),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                category = item.key
                                manualCat = true
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = item.tint,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = item.label,
                            fontSize = 10.5.sp,
                            color = if (selected) Color.White else Color(0xFFCBD5E1),
                            maxLines = 1
                        )
                    }
                }

                val isExtraSelected = ExtraCategories.contains(category)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(66.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (showMoreCategories || isExtraSelected) Color(0xFF132238) else Color(0xFF0A0F1B)
                        )
                        .border(
                            width = if (showMoreCategories || isExtraSelected) 1.3.dp else 1.dp,
                            color = if (showMoreCategories || isExtraSelected) Color(0xFF38BDF8) else Color(0xFF202A3E),
                            shape = RoundedCornerShape(16.dp)
                        )
                        .clickable { showMoreCategories = !showMoreCategories },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "More Categories",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = if (isExtraSelected) category.lowercase(Locale.US)
                            .replaceFirstChar { it.uppercase() } else "More",
                        fontSize = 10.5.sp,
                        color = if (isExtraSelected) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                        maxLines = 1
                    )
                }
            }

            if (showMoreCategories) {
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ExtraCategories) { extra ->
                        val selected = category == extra
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) Color(0xFF38BDF8) else Color(0xFF0A0F1B))
                                .border(1.dp, if (selected) Color(0xFF38BDF8) else Color(0xFF243047), CircleShape)
                                .clickable {
                                    category = extra
                                    manualCat = true
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = extra,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color(0xFF04101C) else Color(0xFFCBD5E1)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF070B14))
                        .border(1.dp, Color(0xFF232D42), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Note:",
                        fontSize = 11.sp,
                        color = Color(0xFF64748B),
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    BasicTextField(
                        value = noteInput,
                        onValueChange = onNoteChange,
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                        cursorBrush = SolidColor(Color(0xFF38BDF8)),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Card 4: 3. UPI Apps (Auto Record & Update Bal)
        GlassCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GridView,
                    contentDescription = "UPI Apps",
                    tint = Color(0xFFCBD5E1),
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = Color(0xFFE2E8F0), fontWeight = FontWeight.Medium)) {
                            append("3. UPI Apps ")
                        }
                        withStyle(SpanStyle(color = Color(0xFF8B95A8), fontSize = 12.5.sp)) {
                            append("(Auto Record & Update Bal)")
                        }
                    },
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                UpiChannel.entries.forEach { ch ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .height(68.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(Color(0xFF0A0F1B))
                            .border(1.dp, Color(0xFF1F2A3E), RoundedCornerShape(15.dp))
                            .clickable {
                                val amt = amountInput.trim().toDoubleOrNull()
                                if (amt == null || amt <= 0.0) {
                                    Toast.makeText(context, "Enter amount first", Toast.LENGTH_SHORT).show()
                                    return@clickable
                                }
                                val item = SpendItem(
                                    id = System.currentTimeMillis(),
                                    amount = amt,
                                    note = noteInput.trim().ifBlank {
                                        scannedPayee.ifBlank { scannedUpiId.ifBlank { "UPI Spend" } }
                                    },
                                    category = category,
                                    upiApp = ch.label,
                                    time24 = now24h(),
                                    date = todayIso()
                                )
                                onAutoRecord(item)
                                launchUpiSafe(context, scannedQr, amt, ch)
                                onAmountChange("")
                                onNoteChange("")
                                manualCat = false
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        UpiBrandIcon(channel = ch)
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = ch.label,
                            fontSize = if (ch == UpiChannel.AMAZON_PAY) 7.5.sp else 9.sp,
                            color = Color(0xFFCBD5E1),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpiBrandIcon(channel: UpiChannel) {
    when (channel) {
        UpiChannel.GPAY -> {
            Canvas(modifier = Modifier.size(26.dp)) {
                val w = size.width
                val h = size.height
                val sw = 4.2.dp.toPx()
                // Blue left stroke
                drawLine(
                    color = Color(0xFF4285F4),
                    start = Offset(w * 0.22f, h * 0.56f),
                    end = Offset(w * 0.44f, h * 0.24f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                // Green mid-left stroke
                drawLine(
                    color = Color(0xFF34A853),
                    start = Offset(w * 0.42f, h * 0.74f),
                    end = Offset(w * 0.64f, h * 0.30f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                // Yellow mid-right stroke
                drawLine(
                    color = Color(0xFFFBBC05),
                    start = Offset(w * 0.60f, h * 0.66f),
                    end = Offset(w * 0.78f, h * 0.42f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                // Red accent top-right
                drawLine(
                    color = Color(0xFFEA4335),
                    start = Offset(w * 0.54f, h * 0.26f),
                    end = Offset(w * 0.74f, h * 0.42f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }
        }

        UpiChannel.PHONEPE -> {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF5F259F)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "पे",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }

        UpiChannel.PAYTM -> {
            Box(
                modifier = Modifier.height(26.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = Color(0xFFE2E8F0), fontWeight = FontWeight.ExtraBold)) {
                            append("pay")
                        }
                        withStyle(SpanStyle(color = Color(0xFF00BAF2), fontWeight = FontWeight.ExtraBold)) {
                            append("tm")
                        }
                    },
                    fontSize = 9.5.sp,
                    letterSpacing = (-0.4).sp
                )
            }
        }

        UpiChannel.BHIM -> {
            Canvas(modifier = Modifier.size(26.dp)) {
                val w = size.width
                val h = size.height
                val orangeTri = Path().apply {
                    moveTo(w * 0.24f, h * 0.14f)
                    lineTo(w * 0.68f, h * 0.50f)
                    lineTo(w * 0.18f, h * 0.86f)
                    close()
                }
                val greenTri = Path().apply {
                    moveTo(w * 0.44f, h * 0.14f)
                    lineTo(w * 0.86f, h * 0.50f)
                    lineTo(w * 0.38f, h * 0.86f)
                    close()
                }
                drawPath(greenTri, color = Color(0xFF16A34A))
                drawPath(orangeTri, color = Color(0xFFF97316))
            }
        }

        UpiChannel.AMAZON_PAY -> {
            Box(
                modifier = Modifier.size(26.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "a",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.offset(y = (-3).dp)
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val smile = Path().apply {
                        moveTo(w * 0.16f, h * 0.76f)
                        quadraticTo(w * 0.50f, h * 0.96f, w * 0.84f, h * 0.74f)
                    }
                    drawPath(
                        smile,
                        color = Color(0xFFFF9900),
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }
        }

        UpiChannel.MORE -> {
            Box(
                modifier = Modifier.size(26.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "More UPI",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun PayPulseBottomNav(
    currentTab: SpendTab,
    onSelect: (SpendTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .fillMaxWidth()
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF121827).copy(alpha = 0.92f),
                        Color(0xFF0A0E19).copy(alpha = 0.96f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color(0xFF38BDF8).copy(alpha = 0.35f),
                        Color.White.copy(alpha = 0.12f),
                        Color(0xFF38BDF8).copy(alpha = 0.25f)
                    )
                ),
                shape = CircleShape
            )
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SpendTab.entries.forEach { item ->
            val active = item == currentTab
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .clip(CircleShape)
                    .then(
                        if (active) {
                            Modifier
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color(0xFF60A5FA),
                                            Color(0xFF2563EB)
                                        )
                                    )
                                )
                                .border(1.dp, Color(0xFF93C5FD).copy(alpha = 0.6f), CircleShape)
                        } else {
                            Modifier.background(Color.Transparent)
                        }
                    )
                    .clickable { onSelect(item) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.title,
                        tint = if (active) Color.White else Color(0xFF8B95A8),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.title,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Color.White else Color(0xFF8B95A8)
                    )
                }
            }
        }
    }
}

@Composable
private fun AddMoneyDialog(
    currentBankName: String,
    currentBalance: Double,
    onDismiss: () -> Unit,
    onAddFunds: (Double) -> Unit,
    onSetExact: (String, Double) -> Unit
) {
    var addMode by remember { mutableStateOf(true) }
    var amountText by remember { mutableStateOf("") }
    var bankText by remember { mutableStateOf(currentBankName) }

    Dialog(onDismissRequest = onDismiss) {
        GlassCard {
            Text(
                text = if (addMode) "Add Money to Balance" else "Set Exact Balance",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "+ Add Funds", false to "Edit Total").forEach { (isAdd, label) ->
                    val selected = addMode == isAdd
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (selected) Color(0xFF2563EB) else Color(0xFF0A0F1B))
                            .border(1.dp, if (selected) Color(0xFF60A5FA) else Color(0xFF243047), CircleShape)
                            .clickable {
                                addMode = isAdd
                                amountText = if (isAdd) "" else String.format(Locale.US, "%.2f", currentBalance)
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (selected) Color.White else Color(0xFF94A3B8)
                        )
                    }
                }
            }

            if (!addMode) {
                Spacer(modifier = Modifier.height(12.dp))
                Text("Account Label", fontSize = 11.sp, color = Color(0xFF94A3B8))
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF070B14))
                        .border(1.dp, Color(0xFF232D42), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 11.dp)
                ) {
                    BasicTextField(
                        value = bankText,
                        onValueChange = { bankText = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(Color(0xFF38BDF8)),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = if (addMode) "Amount to Add (₹)" else "Total Balance (₹)",
                fontSize = 11.sp,
                color = Color(0xFF94A3B8)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF070B14))
                    .border(1.dp, Color(0xFF232D42), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                BasicTextField(
                    value = amountText,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() || it == '.' }
                        if (filtered.count { it == '.' } <= 1) amountText = filtered
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    cursorBrush = SolidColor(Color(0xFF38BDF8)),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0F1626))
                        .border(1.dp, Color(0xFF28344D), CircleShape)
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("Cancel", fontSize = 13.sp, color = Color(0xFF94A3B8))
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xFF3B82F6), Color(0xFF38BDF8))
                            )
                        )
                        .clickable {
                            val parsed = amountText.trim().toDoubleOrNull()
                            if (parsed != null && parsed >= 0.0) {
                                if (addMode && parsed > 0.0) {
                                    onAddFunds(parsed)
                                } else if (!addMode) {
                                    onSetExact(bankText, parsed)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (addMode) "Add" else "Save",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryScreen(
    spends: List<SpendItem>,
    onDelete: (SpendItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "Transaction History",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
        if (spends.isEmpty()) {
            item {
                GlassCard {
                    Text(
                        text = "No transactions recorded yet.",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp)
                    )
                }
            }
        } else {
            items(spends, key = { it.id }) { item ->
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "₹${String.format(Locale.US, "%.2f", item.amount)}  •  ${item.category}",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF38BDF8)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = item.note,
                                fontSize = 13.5.sp,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${item.date}  |  ${item.time24}  |  ${item.upiApp}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                color = Color(0xFF8B95A8)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1A1118))
                                .border(1.dp, Color(0xFF5B212A), CircleShape)
                                .clickable { onDelete(item) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete",
                                tint = Color(0xFFF87171),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportScreen(
    context: Context,
    spends: List<SpendItem>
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
            .padding(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Monthly Report",
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xFF0A0F1B))
                        .border(1.dp, Color(0xFF232E45), CircleShape)
                        .clickable { month = month.minusMonths(1) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text("Prev", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                }
                Text(
                    text = month.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = Color(0xFF38BDF8)
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xFF0A0F1B))
                        .border(1.dp, Color(0xFF232E45), CircleShape)
                        .clickable { month = month.plusMonths(1) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text("Next", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                }
            }
        }

        GlassCard {
            Text(
                text = "Month Total Spend",
                fontSize = 12.sp,
                color = Color(0xFF94A3B8)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "₹${String.format(Locale.US, "%.2f", total)}",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = "${monthItems.size} transaction(s)",
                fontSize = 12.sp,
                color = Color(0xFF8B95A8)
            )
        }

        GlassCard {
            Text(
                text = "Category Breakdown",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFE2E8F0)
            )
            Spacer(modifier = Modifier.height(10.dp))
            if (byCat.isEmpty()) {
                Text("No records for $month", fontSize = 13.sp, color = Color(0xFF8B95A8))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    byCat.forEach { (cat, sum) ->
                        val pct = if (total > 0.0) (sum / total) * 100.0 else 0.0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF080D18))
                                .border(1.dp, Color(0xFF1F2B42), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(cat, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp, color = Color.White)
                            Text(
                                text = "₹${String.format(Locale.US, "%.2f", sum)} (${String.format(Locale.US, "%.1f", pct)}%)",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = Color(0xFF38BDF8)
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(CircleShape)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(Color(0xFF3B82F6), Color(0xFF38BDF8))
                    )
                )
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "Share",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Share Monthly Report",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun QrScannerOverlay(
    onQrScanned: (String) -> Unit,
    onOpenGallery: () -> Unit,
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
                .border(2.dp, Color(0xFF38BDF8), RoundedCornerShape(24.dp))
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
                    .border(1.dp, Color(0xFF2B3550), CircleShape)
                    .clickable {
                        torchOn = !torchOn
                        cameraRef?.cameraControl?.enableTorch(torchOn)
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (torchOn) "Flash On" else "Flash Off",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    color = if (torchOn) Color(0xFF38BDF8) else Color.White
                )
            }

            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xCC0E1320))
                    .border(1.dp, Color(0xFF2B3550), CircleShape)
                    .clickable { onClose() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Close",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    color = Color(0xFFF87171)
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color(0xFF3B82F6), Color(0xFF38BDF8))
                        )
                    )
                    .clickable { onOpenGallery() }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = "Gallery QR",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Upload from Gallery",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = Color.White
                    )
                }
            }

            Text(
                text = "Point camera at any QR code",
                fontSize = 12.sp,
                color = Color.White,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xCC0E1320))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    }
}
