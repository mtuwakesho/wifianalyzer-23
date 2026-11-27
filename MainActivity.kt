package com.example.wifianalyzer

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.exp

private val AppBackground = Color(0xFF07120F)
private val CardBackground = Color(0xFF10211C)
private val CardElevated = Color(0xFF142923)
private val TextPrimary = Color(0xFFF0F7F3)
private val TextMuted = Color(0xFF92AAA0)
private val Accent = Color(0xFF7BE0B2)
private val AccentDeep = Color(0xFF2BA879)
private val BorderColor = Color(0xFF233A32)
private val SpectrumColors = listOf(
    Color(0xFF7BE0B2), Color(0xFF65C9F4), Color(0xFFFFC66D), Color(0xFFE690FF),
    Color(0xFFFA8585), Color(0xFF9EA9FF), Color(0xFFB4E871), Color(0xFFFF9D68),
)

private enum class RadioBand(val title: String, val range: IntRange, val sigma: Float) {
    GHZ_24("2.4 GHz", 1..14, 2.1f),
    GHZ_5("5 GHz", 32..177, 7.0f),
    GHZ_6("6 GHz", 1..233, 11.0f),
}

private data class WifiNetwork(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequency: Int,
    val channel: Int,
    val band: RadioBand?,
    val security: String,
) {
    val displayBand: String get() = band?.title ?: "Other"
    val color: Color get() = SpectrumColors[(bssid.hashCode() and Int.MAX_VALUE) % SpectrumColors.size]
}

private enum class SetupAction(val label: String, val intentAction: String) {
    LOCATION("Open location settings", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
    WIFI("Open Wi-Fi settings", Settings.ACTION_WIFI_SETTINGS),
}

class MainActivity : ComponentActivity() {
    private lateinit var wifiManager: WifiManager
    private lateinit var permissionLauncher: ActivityResultLauncher<String>
    private var receiverRegistered = false

    private val networks = mutableStateOf<List<WifiNetwork>>(emptyList())
    private val scanStatus = mutableStateOf("Ready when you are. Start a scan to map nearby networks.")
    private val scanning = mutableStateOf(false)
    private val locationPermissionGranted = mutableStateOf(false)
    private val setupAction = mutableStateOf<SetupAction?>(null)

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
            val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            readScanResults()
            scanning.value = false
            scanStatus.value = if (updated) {
                "Updated just now · ${networks.value.size} access points found"
            } else {
                "Showing recent results · Android limited the scan frequency"
            }
            setupAction.value = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        locationPermissionGranted.value = hasLocationPermission()
        window.statusBarColor = android.graphics.Color.rgb(7, 18, 15)
        window.navigationBarColor = android.graphics.Color.rgb(7, 18, 15)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            locationPermissionGranted.value = granted
            if (granted) {
                requestWifiScan()
            } else {
                scanning.value = false
                scanStatus.value = "Precise location permission is needed to read Wi-Fi scan results."
                setupAction.value = null
            }
        }

        setContent {
            AnalyzerTheme {
                WifiAnalyzerScreen(
                    networks = networks.value,
                    scanStatus = scanStatus.value,
                    scanning = scanning.value,
                    locationPermissionGranted = locationPermissionGranted.value,
                    setupAction = setupAction.value,
                    onScan = ::requestWifiScan,
                    onSetupAction = ::openSetupAction,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            ContextCompat.registerReceiver(this, scanReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            receiverRegistered = true
        }
        locationPermissionGranted.value = hasLocationPermission()
        if (locationPermissionGranted.value) {
            readScanResults()
            if (networks.value.isNotEmpty() && !scanning.value) {
                scanStatus.value = "Most recent device scan · tap Scan to refresh"
            }
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(scanReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestWifiScan() {
        if (!hasLocationPermission()) {
            locationPermissionGranted.value = false
            permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
            return
        }
        locationPermissionGranted.value = true
        setupAction.value = null

        if (!wifiManager.isWifiEnabled) {
            scanning.value = false
            scanStatus.value = "Wi-Fi is turned off. Enable it to scan nearby access points."
            setupAction.value = SetupAction.WIFI
            return
        }

        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val locationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
        if (!locationEnabled) {
            scanning.value = false
            scanStatus.value = "Location services are off. Android requires them for Wi-Fi scans."
            setupAction.value = SetupAction.LOCATION
            return
        }

        scanning.value = true
        scanStatus.value = "Scanning nearby networks…"
        try {
            @Suppress("DEPRECATION")
            val started = wifiManager.startScan()
            if (!started) {
                readScanResults()
                scanning.value = false
                scanStatus.value = "Showing recent results · Android limited the scan frequency"
            }
        } catch (_: SecurityException) {
            scanning.value = false
            scanStatus.value = "Android did not allow this scan. Check location permission and device settings."
        }
    }

    private fun readScanResults() {
        if (!hasLocationPermission()) return
        try {
            @Suppress("DEPRECATION")
            val found = wifiManager.scanResults
            networks.value = found
                .map(::toWifiNetwork)
                .distinctBy { it.bssid }
                .sortedByDescending { it.rssi }
        } catch (_: SecurityException) {
            scanStatus.value = "Android requires location permission to show scan results."
        }
    }

    private fun openSetupAction() {
        val action = setupAction.value ?: return
        startActivity(Intent(action.intentAction))
    }
}

private fun toWifiNetwork(result: ScanResult): WifiNetwork {
    val frequency = result.frequency
    val band = when (frequency) {
        in 2400..2500 -> RadioBand.GHZ_24
        in 5000..5924 -> RadioBand.GHZ_5
        in 5925..7125 -> RadioBand.GHZ_6
        else -> null
    }
    val channel = when {
        frequency == 2484 -> 14
        frequency in 2412..2472 -> (frequency - 2407) / 5
        frequency in 5000..5924 -> (frequency - 5000) / 5
        frequency in 5925..7125 -> (frequency - 5950) / 5
        else -> 0
    }
    val capabilities = result.capabilities.orEmpty().uppercase()
    val security = when {
        "SAE" in capabilities || "WPA3" in capabilities -> "WPA3"
        "EAP" in capabilities -> "Enterprise"
        "WPA2" in capabilities -> "WPA2"
        "WPA" in capabilities -> "WPA"
        "WEP" in capabilities -> "WEP"
        else -> "Open"
    }
    return WifiNetwork(
        ssid = result.SSID.takeIf { it.isNotBlank() } ?: "Hidden network",
        bssid = result.BSSID.orEmpty(),
        rssi = result.level,
        frequency = frequency,
        channel = channel,
        band = band,
        security = security,
    )
}

@Composable
private fun AnalyzerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = AppBackground, surface = CardBackground)) {
        Surface(modifier = Modifier.fillMaxSize(), color = AppBackground, content = content)
    }
}

@Composable
private fun WifiAnalyzerScreen(
    networks: List<WifiNetwork>,
    scanStatus: String,
    scanning: Boolean,
    locationPermissionGranted: Boolean,
    setupAction: SetupAction?,
    onScan: () -> Unit,
    onSetupAction: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf("Overview") }
    var selectedBand by remember { mutableStateOf(RadioBand.GHZ_24) }
    var userSelectedBand by remember { mutableStateOf(false) }
    var expandedBssids by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(networks) {
        if (networks.isNotEmpty() && !userSelectedBand) {
            selectedBand = networks.mapNotNull { it.band }.groupingBy { it }.eachCount()
                .maxByOrNull { it.value }?.key ?: RadioBand.GHZ_24
        }
    }

    val strongest = networks.maxByOrNull { it.rssi }
    val busiestChannel = networks.filter { it.channel > 0 }
        .groupingBy { it.band to it.channel }.eachCount().maxByOrNull { it.value }?.key

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 14.dp, bottom = 32.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("FIELD TOOLS  /  01", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.7.sp)
                Spacer(Modifier.height(5.dp))
                Text("WiFi analyzer", color = TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
            }
            Surface(
                modifier = Modifier.size(54.dp).clickable(onClick = onScan),
                shape = CircleShape,
                color = if (scanning) AccentDeep else CardElevated,
                border = androidx.compose.foundation.BorderStroke(1.dp, if (scanning) Accent else BorderColor),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (scanning) "···" else "↻", color = TextPrimary, fontSize = 27.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = CardBackground,
            border = androidx.compose.foundation.BorderStroke(1.dp, BorderColor),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (scanning) Accent else AccentDeep))
                    Spacer(Modifier.width(9.dp))
                    Text(if (scanning) "LIVE SCAN" else "DEVICE STATUS", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(scanStatus, color = TextPrimary, fontSize = 13.sp, lineHeight = 19.sp)
                if (setupAction != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        setupAction.label.uppercase() + "  ↗",
                        modifier = Modifier.clickable(onClick = onSetupAction),
                        color = Accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                } else if (!locationPermissionGranted && networks.isEmpty()) {
                    Spacer(Modifier.height(5.dp))
                    Text("Precise location permission lets Android provide nearby Wi-Fi scan results.", color = TextMuted, fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            MetricCard("NETWORKS", networks.size.toString(), Modifier.weight(1f))
            MetricCard("STRONGEST", strongest?.let { "${it.rssi} dBm" } ?: "—", Modifier.weight(1f))
            MetricCard(
                "BUSIEST CH",
                busiestChannel?.let { (band, channel) ->
                    val bandMark = when (band) {
                        RadioBand.GHZ_24 -> "2G"
                        RadioBand.GHZ_5 -> "5G"
                        RadioBand.GHZ_6 -> "6G"
                        null -> "—"
                    }
                    "$bandMark ch$channel"
                } ?: "—",
                Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            listOf("Overview", "Networks").forEach { tab ->
                Column(
                    modifier = Modifier.clickable { selectedTab = tab },
                    horizontalAlignment = Alignment.Start,
                ) {
                    Text(tab, color = if (selectedTab == tab) TextPrimary else TextMuted, fontSize = 14.sp, fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.width(if (selectedTab == tab) 34.dp else 0.dp).height(2.dp).clip(CircleShape).background(Accent))
                }
            }
        }

        Spacer(Modifier.height(17.dp))
        if (selectedTab == "Overview") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Channel overlap", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Signal footprint by channel", color = TextMuted, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                RadioBand.entries.forEach { band ->
                    BandPill(band = band, selected = selectedBand == band) {
                        selectedBand = band
                        userSelectedBand = true
                    }
                }
            }
            Spacer(Modifier.height(11.dp))
            Surface(shape = RoundedCornerShape(18.dp), color = CardBackground, border = androidx.compose.foundation.BorderStroke(1.dp, BorderColor)) {
                Column(Modifier.fillMaxWidth().padding(13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(selectedBand.title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("${networks.count { it.band == selectedBand }} APs", color = TextMuted, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("Each curve represents one access point", color = TextMuted, fontSize = 10.sp)
                    Spacer(Modifier.height(7.dp))
                    ChannelSpectrumChart(
                        band = selectedBand,
                        networks = networks.filter { it.band == selectedBand }.take(14),
                    )
                    if (networks.none { it.band == selectedBand }) {
                        Text(
                            if (networks.isEmpty()) "Start a scan to view channel activity." else "No access points found in this band.",
                            color = TextMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 7.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            SectionHeading("Strongest networks", "${networks.size} detected")
            Spacer(Modifier.height(10.dp))
            if (networks.isEmpty()) {
                EmptyState(locationPermissionGranted, onScan)
            } else {
                networks.take(5).forEach { network ->
                    NetworkRow(
                        network = network,
                        expanded = network.bssid in expandedBssids,
                        onClick = { expandedBssids = if (network.bssid in expandedBssids) expandedBssids - network.bssid else expandedBssids + network.bssid },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        } else {
            SectionHeading("Nearby access points", "Tap a row for details")
            Spacer(Modifier.height(12.dp))
            if (networks.isEmpty()) {
                EmptyState(locationPermissionGranted, onScan)
            } else {
                networks.forEach { network ->
                    NetworkRow(
                        network = network,
                        expanded = network.bssid in expandedBssids,
                        onClick = { expandedBssids = if (network.bssid in expandedBssids) expandedBssids - network.bssid else expandedBssids + network.bssid },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "Scan results stay on this device. Android may limit how often apps can scan.",
            color = TextMuted,
            fontSize = 10.sp,
            lineHeight = 15.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 10.dp),
        )
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(15.dp), color = CardBackground, border = androidx.compose.foundation.BorderStroke(1.dp, BorderColor)) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 12.dp)) {
            Text(label, color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp, maxLines = 1)
            Spacer(Modifier.height(7.dp))
            Text(value, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BandPill(band: RadioBand, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(30.dp),
        color = if (selected) AccentDeep.copy(alpha = 0.27f) else CardBackground,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) Accent.copy(alpha = 0.65f) else BorderColor),
    ) {
        Text(band.title, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = if (selected) Accent else TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionHeading(title: String, trailing: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(trailing, color = TextMuted, fontSize = 10.sp)
    }
}

@Composable
private fun EmptyState(permissionGranted: Boolean, onScan: () -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = CardBackground, border = androidx.compose.foundation.BorderStroke(1.dp, BorderColor)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("⌁", color = Accent, fontSize = 30.sp)
            Spacer(Modifier.height(4.dp))
            Text(if (permissionGranted) "No scan results yet" else "Ready to map your surroundings", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(
                if (permissionGranted) "Tap Scan above to check for nearby Wi-Fi networks." else "Start a scan and allow precise location so Android can show nearby Wi-Fi networks.",
                color = TextMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(14.dp))
            Surface(modifier = Modifier.clickable(onClick = onScan), shape = RoundedCornerShape(30.dp), color = AccentDeep) {
                Text("START SCAN", modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp), color = TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
        }
    }
}

@Composable
private fun NetworkRow(network: WifiNetwork, expanded: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).animateContentSize(),
        shape = RoundedCornerShape(16.dp),
        color = CardBackground,
        border = androidx.compose.foundation.BorderStroke(1.dp, BorderColor),
    ) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(network.color))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(network.ssid, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "${network.displayBand}  ·  ${if (network.channel > 0) "Ch ${network.channel}" else "Channel —"}  ·  ${network.frequency} MHz",
                        color = TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(7.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text("${network.rssi} dBm", color = signalColor(network.rssi), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    SignalBars(network.rssi)
                }
            }
            if (expanded) {
                Spacer(Modifier.height(11.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(BorderColor))
                Spacer(Modifier.height(9.dp))
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    DetailValue("SECURITY", network.security)
                    DetailValue("BSSID", network.bssid.ifBlank { "Unavailable" })
                    DetailValue("QUALITY", signalQuality(network.rssi))
                }
            }
        }
    }
}

@Composable
private fun DetailValue(label: String, value: String) {
    Column(Modifier.width(100.dp)) {
        Text(label, color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        Spacer(Modifier.height(4.dp))
        Text(value, color = TextPrimary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SignalBars(rssi: Int) {
    val active = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -78 -> 2
        else -> 1
    }
    Canvas(Modifier.width(38.dp).height(13.dp)) {
        val gap = 2.dp.toPx()
        val barWidth = (size.width - gap * 3) / 4
        val heights = listOf(0.34f, 0.56f, 0.78f, 1f)
        heights.forEachIndexed { index, factor ->
            val height = size.height * factor
            drawRoundRect(
                color = if (index < active) signalColor(rssi) else BorderColor,
                topLeft = androidx.compose.ui.geometry.Offset(index * (barWidth + gap), size.height - height),
                size = androidx.compose.ui.geometry.Size(barWidth, height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
            )
        }
    }
}

private fun signalColor(rssi: Int): Color = when {
    rssi >= -55 -> Accent
    rssi >= -67 -> Color(0xFF9EDB83)
    rssi >= -78 -> Color(0xFFFFC66D)
    else -> Color(0xFFFF8A78)
}

private fun signalQuality(rssi: Int): String = when {
    rssi >= -55 -> "Excellent"
    rssi >= -67 -> "Strong"
    rssi >= -78 -> "Fair"
    else -> "Weak"
}

@Composable
private fun ChannelSpectrumChart(band: RadioBand, networks: List<WifiNetwork>) {
    Canvas(Modifier.fillMaxWidth().height(178.dp)) {
        val left = 39.dp.toPx()
        val right = size.width - 8.dp.toPx()
        val top = 11.dp.toPx()
        val bottom = size.height - 25.dp.toPx()
        val plotWidth = right - left
        val plotHeight = bottom - top
        val minChannel = band.range.first.toFloat()
        val maxChannel = band.range.last.toFloat()
        val axisPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(146, 170, 160)
            textSize = 9.sp.toPx()
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        }
        for (step in 0..3) {
            val y = top + plotHeight * step / 3f
            drawLine(BorderColor.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(left, y), androidx.compose.ui.geometry.Offset(right, y), 1.dp.toPx())
            val dbm = -40 - step * 20
            drawContext.canvas.nativeCanvas.drawText("$dbm", 0f, y + 3.dp.toPx(), axisPaint)
        }

        val ticks = when (band) {
            RadioBand.GHZ_24 -> listOf(1, 3, 6, 9, 11, 14)
            RadioBand.GHZ_5 -> listOf(36, 52, 100, 132, 149, 165)
            RadioBand.GHZ_6 -> listOf(1, 37, 73, 109, 145, 181, 217, 233)
        }
        ticks.forEach { channel ->
            val x = left + ((channel - minChannel) / (maxChannel - minChannel)) * plotWidth
            drawLine(BorderColor.copy(alpha = 0.6f), androidx.compose.ui.geometry.Offset(x, top), androidx.compose.ui.geometry.Offset(x, bottom), 1.dp.toPx())
            drawContext.canvas.nativeCanvas.drawText("$channel", x - 5.dp.toPx(), size.height - 4.dp.toPx(), axisPaint)
        }

        val sorted = networks.sortedBy { it.rssi }
        sorted.forEach { network ->
            if (network.channel !in band.range) return@forEach
            val centerX = left + ((network.channel - minChannel) / (maxChannel - minChannel)) * plotWidth
            val normalized = ((network.rssi + 100) / 65f).coerceIn(0.06f, 0.98f)
            val peakY = bottom - normalized * plotHeight
            val sigmaPx = (band.sigma / (maxChannel - minChannel)) * plotWidth
            val radius = sigmaPx * 2.6f
            val path = Path().apply {
                moveTo((centerX - radius).coerceAtLeast(left), bottom)
                for (sample in 0..36) {
                    val x = centerX - radius + (radius * 2f * sample / 36f)
                    val delta = (x - centerX) / sigmaPx
                    val y = bottom - (bottom - peakY) * exp(-0.5f * delta * delta)
                    lineTo(x.coerceIn(left, right), y)
                }
                lineTo((centerX + radius).coerceAtMost(right), bottom)
                close()
            }
            drawPath(path, network.color.copy(alpha = 0.13f))
            drawPath(path, network.color.copy(alpha = 0.78f), style = Stroke(width = 1.7.dp.toPx()))
        }
    }
}
