package com.guarddroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.guarddroid.app.databinding.ActivityMainBinding
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MarkerOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs

    private var lastPermRequestAt = 0L
    private var lastPermLabel = ""
    private var alarmTestJob: Job? = null
    private var advancedExpanded = false
    private var seenProvisionAt = 0L

    // Live Map & Turn-by-Turn Navigation state
    private var googleMap: GoogleMap? = null
    private var selectedMapCoord: GeoParser.Coord? = null
    private var selectedMapTitle: String = ""
    private var selectedMapAccuracyM: Float = 25f
    private var myLatestCoord: GeoParser.Coord? = null
    private var mapLoadedOnce = false

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshAll() }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { refreshAll() }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        val granted = result == PackageManager.PERMISSION_GRANTED
        Toast.makeText(
            this,
            if (granted) "Akses Shizuku diberikan" else "Akses Shizuku ditolak",
            Toast.LENGTH_SHORT,
        ).show()
        EventLog.append(this, "SHIZUKU", if (granted) "Akses pemulihan lanjutan aktif" else "Akses ditolak")
        if (granted) {
            // Lock in permanent WRITE_SECURE_SETTINGS & runtime permissions immediately while Shizuku is alive
            lifecycleScope.launch {
                PrivilegedShell.grantSelfPermissions(this@MainActivity, prefs)
                refreshAll()
            }
        } else {
            refreshAll()
        }
    }

    private val groupPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val elapsed = SystemClock.elapsedRealtime() - lastPermRequestAt
        val denied = result.filterValues { !it }.keys
        if (denied.isEmpty()) {
            if (SimMonitor.ensureBaseline(this, prefs)) {
                EventLog.append(this, "SIM_INIT", "Kartu SIM utama direkam")
            }
            Toast.makeText(this, "Izin $lastPermLabel aktif", Toast.LENGTH_SHORT).show()
            refreshAll()
            return@registerForActivityResult
        }

        val permanentlyBlocked = elapsed < 450L || denied.any { perm ->
            !ActivityCompat.shouldShowRequestPermissionRationale(this, perm)
        }
        refreshAll()

        if (permanentlyBlocked) {
            showRestrictedSettingsDialog(lastPermLabel)
        } else {
            Toast.makeText(
                this,
                "Izin $lastPermLabel belum disetujui. Ketuk lagi untuk mencoba ulang.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val bgLocLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val elapsed = SystemClock.elapsedRealtime() - lastPermRequestAt
        refreshAll()
        if (granted) {
            Toast.makeText(this, "Lokasi sepanjang waktu aktif", Toast.LENGTH_SHORT).show()
        } else if (elapsed < 450L) {
            showRestrictedSettingsDialog("Lokasi sepanjang waktu")
        } else {
            Toast.makeText(
                this,
                "Pilih 'Izinkan sepanjang waktu' agar pelacakan tetap aktif saat layar terkunci.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }

        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs(this)

        applySystemInsets()
        setupBottomNavigation()
        populateSettingsFields()
        seenProvisionAt = prefs.lastProvisionAt

        if (SimMonitor.ensureBaseline(this, prefs)) {
            EventLog.append(this, "SIM_INIT", "Kartu SIM utama direkam")
        }

        // Cache current last-known location quietly on launch so offline fallback always has a point.
        Locator.fastLastKnown(this)?.let { LocationCache.save(this, it) }
        lifecycleScope.launch {
            Locator.lastKnownAny(this@MainActivity)?.let {
                LocationCache.save(this@MainActivity, it)
                refreshAll()
            }
        }

        // Keep persistent background guard synced so SMS/SIM/Airplane-Mode work even when app is closed.
        WatchdogService.sync(this)

        // Tab 1: Home
        b.btnEmergencyGuide.setOnClickListener { showEmergencyGuideDialog() }
        b.btnShareCard.setOnClickListener { shareRecoveryCard() }
        b.rowSummaryCode.setOnClickListener {
            b.bottomNav.selectedItemId = R.id.nav_settings
            b.editCode.requestFocus()
        }
        b.rowSummaryContacts.setOnClickListener {
            b.bottomNav.selectedItemId = R.id.nav_settings
            b.editTrusted.requestFocus()
        }
        b.rowSummaryRoot.setOnClickListener {
            b.bottomNav.selectedItemId = R.id.nav_settings
            b.pageSettings.post { b.pageSettings.smoothScrollTo(0, b.cardRootControl.top) }
        }
        b.rowSummaryAdmin.setOnClickListener { toggleAdmin() }
        b.rowSummarySim.setOnClickListener { showSimDialog() }
        b.rowCachedLocation.setOnClickListener { captureAndCacheLocationNow() }
        b.rowSystemPermissions.setOnClickListener { showPermissionsDialog() }

        // Tab 2: Map & Navigation
        setupMapViews()
        b.btnRefreshMap.setOnClickListener { loadOwnLocationOnMap() }
        b.btnNavigateGoogleMaps.setOnClickListener { launchGoogleMapsNavigation() }
        b.btnPasteSmsTrack.setOnClickListener { pasteSmsForTracking() }
        b.btnPlotSmsTrack.setOnClickListener { plotPastedSmsOnMap() }

        // Tab 3: Commands & Guide
        b.btnCommandsGuide.setOnClickListener { showEmergencyGuideDialog() }
        b.togglePinCopyMode.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) refreshCommandRows()
        }
        b.btnCopyAllCommands.setOnClickListener { copyAllCommandsToClipboard() }
        b.btnVerifyDevice.setOnClickListener { showVerifyMenuDialog() }
        b.btnClearHistory.setOnClickListener {
            EventLog.clear(this)
            refreshHistory()
            Toast.makeText(this, "Riwayat aktivitas dibersihkan", Toast.LENGTH_SHORT).show()
        }

        // Tab 4: Settings & Root Full Control
        b.switchPin.setOnCheckedChangeListener { _, isChecked ->
            b.layoutPin.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (!isChecked) b.layoutPin.error = null
        }
        // Apply critical background toggles immediately so users don't have to remember to tap Save before testing!
        b.switchAntiAirplane.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.antiAirplaneMode != isChecked) {
                prefs.antiAirplaneMode = isChecked
                WatchdogService.sync(this)
                refreshAll()
            }
        }
        b.switchBgGuard.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.backgroundGuardEnabled != isChecked) {
                prefs.backgroundGuardEnabled = isChecked
                WatchdogService.sync(this)
                refreshAll()
            }
        }
        b.rowAdvancedToggle.setOnClickListener {
            advancedExpanded = !advancedExpanded
            b.panelAdvanced.visibility = if (advancedExpanded) View.VISIBLE else View.GONE
            b.txtAdvancedAction.text = if (advancedExpanded) "Tutup" else "Buka"
        }
        b.btnShizukuConnect.setOnClickListener { handleShizukuAction() }
        b.btnShizukuGuide.setOnClickListener { showShizukuGuide() }
        b.btnTestRoot.setOnClickListener { testAndAuthorizeRoot() }
        b.btnTestRootRadios.setOnClickListener { testRootRadioControl() }
        b.btnShizukuGrant.setOnClickListener { grantPermissionsViaShizuku() }
        b.btnOpenAppSettings.setOnClickListener { openAppSettings() }
        b.btnSave.setOnClickListener { saveSettings() }

        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        refreshAll()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.lastProvisionAt != seenProvisionAt) {
            seenProvisionAt = prefs.lastProvisionAt
            populateSettingsFields()
        }
        if (SimMonitor.ensureBaseline(this, prefs)) {
            EventLog.append(this, "SIM_INIT", "Kartu SIM utama diperbarui")
        }
        refreshAll()
    }

    override fun onDestroy() {
        alarmTestJob?.cancel()
        AlarmPlayer.stop()
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        super.onDestroy()
    }

    private fun applySystemInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(b.rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, 0)
            b.bottomNav.setPadding(0, 0, 0, sysBars.bottom)
            val imeExtra = (ime.bottom - sysBars.bottom).coerceAtLeast(0)
            b.pageSettings.setPadding(0, 0, 0, imeExtra)
            b.pageMap.setPadding(0, 0, 0, imeExtra)
            insets
        }
    }

    private fun setupBottomNavigation() {
        b.bottomNav.setOnItemSelectedListener { item ->
            b.pageHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            b.pageMap.visibility = if (item.itemId == R.id.nav_map) View.VISIBLE else View.GONE
            b.pageCommands.visibility = if (item.itemId == R.id.nav_commands) View.VISIBLE else View.GONE
            b.pageSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE
            if (item.itemId == R.id.nav_map && !mapLoadedOnce) {
                mapLoadedOnce = true
                loadOwnLocationOnMap()
            }
            refreshAll()
            true
        }
    }

    // ---- Live Map & Gojek-Style Google Maps Turn-by-Turn Navigation ---------

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupMapViews() {
        if (BuildConfig.MAPS_API_KEY.isNotBlank()) {
            b.googleMapContainer.visibility = View.VISIBLE
            b.webMapView.visibility = View.GONE
            val existing = supportFragmentManager.findFragmentById(R.id.googleMapContainer) as? SupportMapFragment
            val frag = existing ?: SupportMapFragment.newInstance().also {
                supportFragmentManager.beginTransaction()
                    .replace(R.id.googleMapContainer, it)
                    .commit()
            }
            frag.getMapAsync { map ->
                googleMap = map
                map.uiSettings.isZoomControlsEnabled = true
                map.uiSettings.isCompassEnabled = true
                selectedMapCoord?.let { renderMapMarker(it, selectedMapTitle, selectedMapAccuracyM) }
            }
        } else {
            b.googleMapContainer.visibility = View.GONE
            b.webMapView.visibility = View.VISIBLE
            b.webMapView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = "GuardDroidAndroidApp/1.5"
            }
            b.webMapView.webViewClient = WebViewClient()
            b.webMapView.setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            // Show cached location immediately if available
            LocationCache.get(this)?.let { cached ->
                val coord = GeoParser.Coord(cached.lat, cached.lon)
                myLatestCoord = coord
                updateMapSelection(
                    coord = coord,
                    title = "Lokasi terakhir perangkat ini",
                    accuracyM = cached.accuracyM.coerceAtLeast(10).toFloat(),
                    detail = buildString {
                        append(String.format(java.util.Locale.US, "%.6f, %.6f", coord.lat, coord.lon))
                        if (cached.address.isNotBlank()) append("\n${cached.address}")
                    },
                )
            }
        }
    }

    private fun loadOwnLocationOnMap() {
        if (!Locator.hasPermission(this)) {
            b.txtMapTargetTitle.text = "Izin lokasi belum aktif"
            b.txtMapTargetMeta.text = "Aktifkan izin lokasi di tab Beranda agar peta dapat mendeteksi posisi perangkat."
            return
        }
        b.progressMap.visibility = View.VISIBLE
        b.btnRefreshMap.isEnabled = false
        b.txtMapTargetTitle.text = "Mendeteksi lokasi GPS..."

        lifecycleScope.launch {
            try {
                val loc = Locator.current(this@MainActivity)
                if (loc != null) {
                    val coord = GeoParser.Coord(loc.latitude, loc.longitude)
                    myLatestCoord = coord
                    val report = Reporter.locationReport(this@MainActivity, loc)
                    val addrLine = report.lines().lastOrNull()?.takeIf { !it.startsWith("Peta:") && !it.startsWith("Arah:") && !it.startsWith("+/-") }.orEmpty()
                    val detail = buildString {
                        append(String.format(java.util.Locale.US, "%.6f, %.6f  •  Akurasi +/-%dm", coord.lat, coord.lon, loc.accuracy.toInt()))
                        if (addrLine.isNotBlank()) append("\n$addrLine")
                    }
                    updateMapSelection(coord, "Lokasi perangkat ini", loc.accuracy, detail)
                } else {
                    val cached = LocationCache.get(this@MainActivity)
                    if (cached != null) {
                        val coord = GeoParser.Coord(cached.lat, cached.lon)
                        updateMapSelection(
                            coord,
                            "Lokasi terakhir tersimpan",
                            cached.accuracyM.coerceAtLeast(25).toFloat(),
                            "${String.format(java.util.Locale.US, "%.6f, %.6f", coord.lat, coord.lon)}\nSinyal GPS langsung belum tersedia.",
                        )
                    } else {
                        b.txtMapTargetTitle.text = "Sinyal GPS belum tersedia"
                        b.txtMapTargetMeta.text = "Pastikan GPS menyala lalu ketuk Perbarui di area terbuka, atau tempel SMS lokasi HP yang hilang di bawah."
                    }
                }
            } finally {
                b.progressMap.visibility = View.GONE
                b.btnRefreshMap.isEnabled = true
            }
        }
    }

    private fun pasteSmsForTracking() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
        if (clip.isBlank()) {
            Toast.makeText(this, "Clipboard masih kosong", Toast.LENGTH_SHORT).show()
            return
        }
        b.editSmsTrackInput.setText(clip)
        plotPastedSmsOnMap()
    }

    private fun plotPastedSmsOnMap() {
        val raw = b.editSmsTrackInput.text?.toString().orEmpty().trim()
        b.layoutSmsTrackInput.error = null
        val coord = GeoParser.extract(raw)
        if (coord == null) {
            b.layoutSmsTrackInput.error = "Koordinat tidak ditemukan. Tempel balasan SMS GuardDroid atau tautan Google Maps."
            return
        }
        val myPos = myLatestCoord ?: Locator.fastLastKnown(this)?.let { GeoParser.Coord(it.latitude, it.longitude) }
        val distLine = if (myPos != null) {
            val meters = GeoParser.distanceMeters(myPos, coord)
            val dir = GeoParser.compassDirection(myPos, coord)
            "\nJarak dari posisi Anda: ${GeoParser.formatDistance(meters)} ke arah $dir"
        } else {
            ""
        }
        val detail = "${String.format(java.util.Locale.US, "%.6f, %.6f", coord.lat, coord.lon)}$distLine\nKetuk Ikuti Arah di Google Maps untuk mulai navigasi."
        updateMapSelection(coord, "Lokasi HP yang dilacak", 20f, detail)
        b.pageMap.smoothScrollTo(0, 0)
        Toast.makeText(this, "Titik HP hilang ditampilkan di peta", Toast.LENGTH_SHORT).show()
    }

    private fun updateMapSelection(
        coord: GeoParser.Coord,
        title: String,
        accuracyM: Float,
        detail: String,
    ) {
        selectedMapCoord = coord
        selectedMapTitle = title
        selectedMapAccuracyM = accuracyM
        b.txtMapTargetTitle.text = title
        b.txtMapTargetMeta.text = detail
        b.btnNavigateGoogleMaps.isEnabled = true
        renderMapMarker(coord, title, accuracyM)
    }

    private fun renderMapMarker(coord: GeoParser.Coord, title: String, accuracyM: Float) {
        val gm = googleMap
        if (gm != null && BuildConfig.MAPS_API_KEY.isNotBlank()) {
            val pos = LatLng(coord.lat, coord.lon)
            gm.clear()
            gm.addMarker(MarkerOptions().position(pos).title(title))
            gm.addCircle(
                CircleOptions()
                    .center(pos)
                    .radius(accuracyM.toDouble().coerceAtLeast(15.0))
                    .strokeWidth(2f)
                    .strokeColor(0xFF14532D.toInt())
                    .fillColor(0x2814532D)
            )
            gm.animateCamera(CameraUpdateFactory.newLatLngZoom(pos, 16f))
            return
        }

        val safeTitle = title.replace("'", "").replace("<", "").replace(">", "")
        val radius = accuracyM.toDouble().coerceIn(15.0, 250.0)
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
              <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
              <style>
                html, body, #map { height: 100%; width: 100%; margin: 0; padding: 0; background: #EFECE5; font-family: sans-serif; }
                .offline-note { padding: 24px; color: #18181B; font-size: 14px; }
              </style>
            </head>
            <body>
              <div id="map"></div>
              <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
              <script>
                (function() {
                  var lat = ${coord.lat}, lon = ${coord.lon};
                  if (typeof L === 'undefined') {
                    document.getElementById('map').innerHTML =
                      '<div class="offline-note"><b>$safeTitle</b><br/>Koordinat: ' + lat.toFixed(6) + ', ' + lon.toFixed(6) + '<br/><br/>Peta visual memerlukan koneksi internet, tetapi tombol <b>Ikuti Arah di Google Maps</b> tetap dapat dibuka.</div>';
                    return;
                  }
                  var map = L.map('map', { zoomControl: true }).setView([lat, lon], 16);
                  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
                    maxZoom: 19,
                    attribution: '&copy; OpenStreetMap'
                  }).addTo(map);
                  L.circle([lat, lon], { radius: $radius, color: '#14532D', fillColor: '#14532D', fillOpacity: 0.16, weight: 2 }).addTo(map);
                  L.marker([lat, lon]).addTo(map).bindPopup('<b>$safeTitle</b>').openPopup();
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
        b.webMapView.loadDataWithBaseURL("https://guarddroid.local/", html, "text/html", "UTF-8", null)
    }

    private fun launchGoogleMapsNavigation() {
        val coord = selectedMapCoord ?: return
        val mode = when (b.toggleNavMode.checkedButtonId) {
            R.id.btnModeMotor -> "l"
            R.id.btnModeWalk -> "w"
            else -> "d"
        }
        val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse(GeoParser.googleNavigationUri(coord, mode))).apply {
            setPackage("com.google.android.apps.maps")
        }
        if (navIntent.resolveActivity(packageManager) != null) {
            startActivity(navIntent)
        } else {
            // Fallback to universal Google Maps web directions if Maps app is absent
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(GeoParser.googleDirectionsUrl(coord)))
            runCatching { startActivity(webIntent) }.onFailure {
                Toast.makeText(this, "Aplikasi Google Maps tidak ditemukan", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- Real-World Recovery Guide & Share ----------------------------------

    private fun showEmergencyGuideDialog() {
        val code = activeCodeOrPlaceholder()
        val pinPart = if (prefs.pinEnabled && prefs.pin.trim().length >= 4) {
            "\n- Jika meminjam HP teman (nomor tak terdaftar), sisipkan PIN: $code ${prefs.pin.trim()}"
        } else {
            ""
        }
        val msg = "GuardDroid bekerja lewat SMS biasa (tanpa akun, tanpa internet).\n" +
            "Ada 2 HP yang terlibat:\n" +
            "- HP ini (HP A): HP yang dijaga agar bisa dilacak.\n" +
            "- HP lain (HP B): HP keluarga/teman yang Anda pakai untuk melacak. HP B TIDAK perlu instal GuardDroid, tidak perlu Shizuku, dan tidak perlu root.\n\n" +
            "LANGKAH MELACAK SAAT HP INI HILANG:\n" +
            "1. Ambil HP keluarga/teman (HP B) lalu buka aplikasi SMS biasa (bukan WhatsApp).\n" +
            "2. Kirim SMS ke nomor HP ini dengan isi:\n" +
            "   $code$pinPart\n" +
            "   (Atau kirim '$code WAKE' untuk memaksa menyalakan GPS, Data & Wi-Fi lalu mengirim lokasi baru.)\n" +
            "3. Dalam hitungan detik, HP ini otomatis membalas SMS berisi:\n" +
            "   - Tautan 'Peta:' & tautan 'Arah:' Google Maps\n" +
            "   - Koordinat, alamat jalan, baterai, jaringan, SIM & menara seluler.\n" +
            "4. Langsung ketuk tautan 'Arah:' di SMS balasan agar Google Maps memandu rute langsung ke lokasi HP ini.\n\n" +
            "JIKA GPS MATI ATAU HP SEMPAT DIMATIKAN:\n" +
            "- GuardDroid terus menyimpan 'Lokasi tersimpan' secara pasif (cek di Beranda). Jika GPS sedang mati, HP ini tetap langsung mengirim lokasi terakhir tersimpan lengkap dengan tautan Arah & ID Menara seluler.\n" +
            "- Jika HP dimatikan atau Mode Pesawat, lokasi terakhir dicatat dan balasan tertunda otomatis terkirim begitu HP hidup/sinyal kembali.\n" +
            "- Jika kartu SIM diganti atau salah sandi layar 3x, HP ini otomatis melapor ke kontak darurat pertama.\n\n" +
            "TIPS UNTUK HP TEMAN:\n" +
            "- Di tab Perintah, jika mode PIN aktif, pilih tab 'HP Lain (+PIN)' agar kode yang disalin sudah otomatis menyertakan PIN."

        AlertDialog.Builder(this)
            .setTitle("Cara Kerja & Panduan Hilang")
            .setMessage(msg)
            .setPositiveButton("Bagikan ke Kontak") { _, _ -> shareRecoveryCard() }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun shareRecoveryCard() {
        val text = buildShareableGuideText()
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Panduan Darurat Pelacakan HP (GuardDroid)")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(share, "Bagikan kartu darurat ke kontak terpercaya"))
    }

    private fun buildShareableGuideText(): String {
        val code = activeCodeOrPlaceholder()
        val pinLine = if (prefs.pinEnabled && prefs.pin.trim().length >= 4) {
            "\nDari HP pinjaman (tidak terdaftar), sertakan PIN: $code ${prefs.pin.trim()} <PERINTAH>"
        } else {
            ""
        }
        return buildString {
            append("Panduan Darurat GuardDroid (Pelacakan HP via SMS)\n")
            append("Kirim SMS berikut ke nomor HP saya jika hilang (tidak butuh internet):\n\n")
            append("- Lacak lokasi sekarang: $code\n")
            append("- Hidupkan GPS, Data & Wi-Fi paksa (Root): $code WAKE\n")
            append("- Lacak berkala tiap 2 menit: $code TRACK\n")
            append("- Hentikan pelacakan: $code TRACK STOP\n")
            append("- Bunyikan alarm keras: $code RING\n")
            append("- Matikan alarm: $code STOP\n")
            append("- Kunci layar jarak jauh: $code LOCK\n")
            append("- Cek status baterai & GPS: $code STATUS")
            append(pinLine)
            append("\n\nCatatan: Jika HP dimatikan/Mode Pesawat, lokasi terakhir dicatat sebelum mati dan laporan terbaru akan terkirim otomatis begitu HP menyala kembali atau SIM diganti.")
        }
    }

    // ---- Permission Actions -------------------------------------------------

    private fun requestSmsPermission() {
        val missing = listOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
        ).filter { !isGranted(it) }
        if (missing.isEmpty()) {
            Toast.makeText(this, "Izin SMS sudah aktif", Toast.LENGTH_SHORT).show()
            return
        }
        launchPermissionGroup("SMS", missing)
    }

    private fun requestLocationPermission() {
        val hasFine = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!hasFine && !hasCoarse) {
            launchPermissionGroup(
                "Lokasi",
                listOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            !isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ) {
            AlertDialog.Builder(this)
                .setTitle("Aktifkan lokasi sepanjang waktu")
                .setMessage(
                    "Di layar berikutnya, pilih 'Izinkan sepanjang waktu' (Allow all the time) " +
                        "dan aktifkan lokasi persis agar pelacakan tetap bekerja saat layar HP mati."
                )
                .setPositiveButton("Lanjutkan") { _, _ ->
                    lastPermRequestAt = SystemClock.elapsedRealtime()
                    bgLocLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }
                .setNegativeButton("Batal", null)
                .show()
            return
        }
        if (!hasFine) {
            launchPermissionGroup(
                "Lokasi persis",
                listOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
            return
        }
        Toast.makeText(this, "Izin lokasi sepanjang waktu sudah aktif", Toast.LENGTH_SHORT).show()
    }

    private fun requestPhonePermission() {
        if (isGranted(Manifest.permission.READ_PHONE_STATE)) {
            Toast.makeText(this, "Izin kartu SIM sudah aktif", Toast.LENGTH_SHORT).show()
            return
        }
        launchPermissionGroup("Kartu SIM", listOf(Manifest.permission.READ_PHONE_STATE))
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (isGranted(Manifest.permission.POST_NOTIFICATIONS)) {
            Toast.makeText(this, "Izin notifikasi sudah aktif", Toast.LENGTH_SHORT).show()
            return
        }
        launchPermissionGroup("Notifikasi", listOf(Manifest.permission.POST_NOTIFICATIONS))
    }

    private fun launchPermissionGroup(label: String, perms: List<String>) {
        lastPermLabel = label
        lastPermRequestAt = SystemClock.elapsedRealtime()
        groupPermLauncher.launch(perms.toTypedArray())
    }

    private fun showRestrictedSettingsDialog(label: String) {
        val shizukuTip = if (PrivilegedShell.isShizukuReady()) {
            "\n\nShizuku terdeteksi aktif: Anda juga dapat memakai tombol 'Izinkan semua akses otomatis via Shizuku' di Pengaturan > Opsi lanjutan."
        } else {
            ""
        }
        AlertDialog.Builder(this)
            .setTitle("Izin $label diblokir Android")
            .setMessage(
                "Android 13 ke atas membatasi izin sensitif untuk aplikasi APK yang dipasang manual.\n\n" +
                    "Cara mengaktifkan:\n" +
                    "1. Ketuk 'Buka Info Aplikasi' di bawah.\n" +
                    "2. Ketuk ikon titik tiga di pojok kanan atas, lalu pilih 'Izinkan pengaturan terbatas'.\n" +
                    "3. Masuk ke menu 'Izin', lalu aktifkan SMS, Lokasi (Izinkan sepanjang waktu), dan Telepon." +
                    shizukuTip
            )
            .setPositiveButton("Buka Info Aplikasi") { _, _ -> openAppSettings() }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showPermissionsDialog() {
        val smsOk = isGranted(Manifest.permission.RECEIVE_SMS) && isGranted(Manifest.permission.SEND_SMS)
        val fineLocOk = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val bgLocOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else fineLocOk
        val phoneOk = isGranted(Manifest.permission.READ_PHONE_STATE)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(Manifest.permission.POST_NOTIFICATIONS)
        } else true
        val pm = getSystemService(PowerManager::class.java)
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(packageName) == true

        val items = mutableListOf(
            "Izin SMS: ${if (smsOk) "Aktif" else "Belum diizinkan"}",
            "Lokasi sepanjang waktu: ${if (fineLocOk && bgLocOk) "Aktif" else "Perlu diatur"}",
            "Deteksi kartu SIM: ${if (phoneOk) "Aktif" else "Belum diizinkan"}",
            "Bebas pembatasan baterai: ${if (batteryExempt) "Aktif" else "Perlu diatur"}",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            items += "Notifikasi: ${if (notifOk) "Aktif" else "Belum diizinkan"}"
        }
        items += "Buka Info Aplikasi Android"

        AlertDialog.Builder(this)
            .setTitle("Izin perangkat")
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> requestSmsPermission()
                    1 -> requestLocationPermission()
                    2 -> requestPhonePermission()
                    3 -> requestBatteryExemption()
                    4 -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        requestNotifPermission()
                    } else {
                        openAppSettings()
                    }
                    else -> openAppSettings()
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showSimDialog() {
        val sim = SimMonitor.inspect(this)
        AlertDialog.Builder(this)
            .setTitle("Kartu SIM terlindungi")
            .setMessage(
                "Kartu SIM aktif saat ini: ${sim.readable}\n\n" +
                    "GuardDroid memantau perubahan kartu SIM untuk mengirim peringatan lokasi otomatis ke kontak darurat pertama. " +
                    "Jika Anda baru saja mengganti kartu SIM sendiri, ketuk Perbarui."
            )
            .setPositiveButton("Perbarui") { _, _ ->
                val label = SimMonitor.resetBaseline(this, prefs)
                EventLog.append(this, "SIM_SYNC", "Kartu SIM utama diperbarui ($label)")
                refreshAll()
                Toast.makeText(this, "Kartu SIM utama diperbarui: $label", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivity(intent)
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm?.isIgnoringBatteryOptimizations(packageName) == true) {
            Toast.makeText(this, "GuardDroid sudah bebas pembatasan baterai", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun toggleAdmin() {
        if (AdminReceiver.isActive(this)) {
            AlertDialog.Builder(this)
                .setTitle("Nonaktifkan anti-hapus?")
                .setMessage("Jika dimatikan, aplikasi dapat dicopot tanpa membuka pengaturan keamanan dan perintah SMS LOCK tidak dapat mengunci layar.")
                .setPositiveButton("Nonaktifkan") { _, _ ->
                    AdminReceiver.dpm(this).removeActiveAdmin(AdminReceiver.component(this))
                    EventLog.append(this, "ADMIN", "Anti-hapus dimatikan")
                    Toast.makeText(this, "Anti-hapus dinonaktifkan", Toast.LENGTH_SHORT).show()
                    refreshAll()
                }
                .setNegativeButton("Batal", null)
                .show()
        } else {
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(this@MainActivity))
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Mencegah pencopotan aplikasi tanpa izin pemilik dan mengaktifkan kunci layar jarak jauh lewat perintah SMS LOCK.",
                )
            }
            runCatching { startActivity(intent) }.onFailure {
                showRestrictedSettingsDialog("Anti-hapus (Device Admin)")
            }
        }
    }

    private fun handleShizukuAction() {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            showShizukuGuide()
            return
        }
        val authorized = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (authorized) {
            Toast.makeText(this, "Shizuku sudah terhubung", Toast.LENGTH_SHORT).show()
        } else {
            Shizuku.requestPermission(SHIZUKU_REQ)
        }
    }

    private fun testAndAuthorizeRoot() {
        b.btnTestRoot.isEnabled = false
        b.btnTestRoot.text = "Memeriksa..."
        lifecycleScope.launch {
            try {
                val diag = PrivilegedShell.testRootAccessDetailed(prefs)
                if (diag.granted) {
                    // Auto-grant all runtime permissions + background location + battery whitelist
                    PrivilegedShell.grantSelfPermissions(this@MainActivity, prefs)
                    SimMonitor.ensureBaseline(this@MainActivity, prefs)
                    EventLog.append(this@MainActivity, "SHIZUKU", "Akses root aktif (${diag.suBinary})")
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Root Penuh Aktif")
                        .setMessage(
                            "GuardDroid berhasil memperoleh akses root (uid=0) melalui ${diag.suBinary} dan seluruh izin sistem otomatis diaktifkan.\n\n" +
                                "Output: ${diag.detail}\n\n" +
                                "Pastikan di Magisk / KernelSU / APatch izin GuardDroid diatur permanen agar tetap aktif setelah restart. Anda bisa langsung menekan 'Uji Nyalakan Radio' untuk menguji kontrol GPS, Data & Wi-Fi."
                        )
                        .setPositiveButton("Uji Nyalakan Radio") { _, _ -> testRootRadioControl() }
                        .setNegativeButton("Tutup", null)
                        .show()
                } else {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Akses Root Belum Aktif")
                        .setMessage(
                            "Gagal mendapatkan akses root melalui ${diag.suBinary}.\n" +
                                "Detail: ${diag.detail}\n\n" +
                                "Cara memperbaiki sesuai jenis root Anda:\n" +
                                "1. KernelSU / APatch: tidak memunculkan pop-up otomatis. Buka KernelSU/APatch > tab Superuser > aktifkan izin 'GuardDroid', lalu coba lagi.\n" +
                                "2. Magisk: buka Magisk > Superuser > izinkan GuardDroid dan pastikan tidak masuk DenyList.\n" +
                                "3. Non-root: gunakan tombol Hubungkan Shizuku."
                        )
                        .setPositiveButton("Tutup", null)
                        .show()
                }
            } finally {
                b.btnTestRoot.isEnabled = true
                refreshAll()
            }
        }
    }

    private fun captureAndCacheLocationNow() {
        if (!Locator.hasPermission(this)) {
            requestLocationPermission()
            return
        }
        b.valCachedLocation.text = "Merekam..."
        lifecycleScope.launch {
            val loc = Locator.current(this@MainActivity) ?: Locator.lastKnownAny(this@MainActivity)
            if (loc != null) {
                Reporter.locationReport(this@MainActivity, loc)
                Toast.makeText(
                    this@MainActivity,
                    "Lokasi tersimpan diperbarui (+/-${loc.accuracy.toInt()}m)",
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Nyalakan GPS sebentar lalu ketuk lagi untuk menyimpan titik cadangan",
                    Toast.LENGTH_LONG,
                ).show()
            }
            refreshAll()
        }
    }

    private fun testRootRadioControl() {
        b.btnTestRootRadios.isEnabled = false
        b.btnTestRootRadios.text = "Menghidupkan..."
        lifecycleScope.launch {
            try {
                val gpsBefore = if (Locator.isLocationEnabled(this@MainActivity)) "ON" else "OFF"
                val netBefore = Reporter.networkSummary(this@MainActivity)
                val airBefore = if (PrivilegedShell.isAirplaneModeOn(this@MainActivity)) "ON" else "OFF"

                val res = PrivilegedShell.wakeAllRadiosAndGrant(this@MainActivity, prefs)
                if (res is PrivilegedShell.Result.Ok) {
                    kotlinx.coroutines.delay(1_500L)
                    val gpsAfter = if (Locator.isLocationEnabled(this@MainActivity)) "ON" else "OFF"
                    val netAfter = Reporter.networkSummary(this@MainActivity)
                    val airAfter = if (PrivilegedShell.isAirplaneModeOn(this@MainActivity)) "ON" else "OFF"
                    val shizukuUid = PrivilegedShell.getShizukuUid()
                    val uidNote = if (shizukuUid >= 0) " (uid=$shizukuUid)" else ""
                    EventLog.append(this@MainActivity, "WAKE", "Uji via ${res.via}: GPS $gpsBefore->$gpsAfter, Net $netBefore->$netAfter")

                    val oemTip = if (gpsAfter == "OFF") {
                        "\n\nCatatan jika GPS masih OFF di Xiaomi/MIUI/HyperOS: aktifkan 'USB Debugging (Security Settings)' di Opsi Pengembang agar Shizuku diizinkan mengubah pengaturan lokasi."
                    } else {
                        ""
                    }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Hasil Uji Kontrol (${res.via}$uidNote)")
                        .setMessage(
                            "Sebelum -> Sesudah:\n" +
                                "- Lokasi (GPS): $gpsBefore -> $gpsAfter\n" +
                                "- Jaringan: $netBefore -> $netAfter\n" +
                                "- Mode Pesawat: $airBefore -> $airAfter\n\n" +
                                "Diagnostik: ${PrivilegedShell.lastDiagnostic}$oemTip"
                        )
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Kontrol Radio Belum Aktif")
                        .setMessage(
                            "Shizuku maupun Root belum dapat mengeksekusi perintah.\n\n" +
                                "Diagnostik: ${PrivilegedShell.lastDiagnostic}\n\n" +
                                "Solusi:\n" +
                                "- Non-root: buka aplikasi Shizuku > Start (lewat USB PC agar tahan Wi-Fi mati) > kembali lalu ketuk Hubungkan Shizuku.\n" +
                                "- Root: aktifkan GuardDroid di KernelSU/APatch/Magisk > ketuk Otorisasi Root."
                        )
                        .setPositiveButton("Otorisasi Root") { _, _ -> testAndAuthorizeRoot() }
                        .setNegativeButton("Tutup", null)
                        .show()
                }
            } finally {
                b.btnTestRootRadios.isEnabled = true
                b.btnTestRootRadios.text = "Uji Nyalakan Radio"
                refreshAll()
            }
        }
    }

    private fun grantPermissionsViaShizuku() {
        b.btnShizukuGrant.isEnabled = false
        lifecycleScope.launch {
            try {
                val res = PrivilegedShell.grantSelfPermissions(this@MainActivity, prefs)
                if (res is PrivilegedShell.Result.Ok) {
                    SimMonitor.ensureBaseline(this@MainActivity, prefs)
                    EventLog.append(this@MainActivity, "SHIZUKU", "Seluruh izin diaktifkan otomatis")
                    Toast.makeText(this@MainActivity, "Seluruh izin berhasil diaktifkan", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Shizuku belum aktif", Toast.LENGTH_LONG).show()
                }
            } finally {
                b.btnShizukuGrant.isEnabled = true
                refreshAll()
            }
        }
    }

    private fun showShizukuGuide() {
        AlertDialog.Builder(this)
            .setTitle("Panduan Kontrol Penuh (Shizuku & Root)")
            .setMessage(
                "Kontrol penuh dipakai agar HP ini bisa menyalakan sendiri GPS, Wi-Fi, Data seluler, dan mematikan Mode Pesawat saat menerima SMS.\n\n" +
                    "PILIHAN 1: HP Tanpa Root (Paling Mudah & Tahan Wi-Fi Mati)\n" +
                    "1. Pasang aplikasi Shizuku lalu buka sekali.\n" +
                    "2. Di HP, aktifkan Opsi Pengembang > USB Debugging (khusus Xiaomi/POCO: aktifkan juga 'USB Debugging Setelan Keamanan').\n" +
                    "3. Colok HP ke PC pakai kabel USB (mode Transfer File), lalu klik 2x file 'scripts/setup_guarddroid_usb.bat' di PC.\n" +
                    "4. Saat pop-up 'Izinkan proses debug USB?' muncul di HP, centang 'Selalu izinkan' lalu ketuk Izinkan.\n" +
                    "5. Selesai! Cabut kabel USB. Shizuku mode USB TETAP HIDUP walau Wi-Fi dimatikan, dan izin lokasi permanen (WRITE_SECURE_SETTINGS) ikut terkunci meski HP direstart.\n" +
                    "(Catatan: jika menyalakan Shizuku lewat Wireless Debugging tanpa PC, Shizuku akan berhenti saat Wi-Fi dimatikan, tetapi izin lokasi permanen tetap bertahan.)\n\n" +
                    "PILIHAN 2: HP Sudah Root (Magisk / KernelSU / APatch)\n" +
                    "- Tahan Wi-Fi mati sekaligus tahan restart penuh tanpa butuh PC.\n" +
                    "- KernelSU/APatch: buka tab Superuser > aktifkan izin 'GuardDroid' dulu (tidak ada pop-up otomatis).\n" +
                    "- Magisk: pastikan GuardDroid tidak masuk DenyList.\n" +
                    "- Kembali ke GuardDroid > Pengaturan > ketuk 'Otorisasi Root' lalu 'Uji Nyalakan Radio'."
            )
            .setPositiveButton("Tutup", null)
            .show()
    }

    // ---- Optional Device Verification Menu (tucked cleanly in Tab 2) --------

    private fun showVerifyMenuDialog() {
        val options = arrayOf(
            "Uji kontrol penuh Root (nyalakan GPS, Data & Wi-Fi)",
            "Periksa pembacaan lokasi GPS",
            "Kirim laporan SMS uji ke kontak darurat",
            if (AlarmPlayer.isRinging) "Hentikan alarm uji" else "Bunyikan alarm uji (5 detik)",
        )
        AlertDialog.Builder(this)
            .setTitle("Uji kesiapan perangkat")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> testRootRadioControl()
                    1 -> runGpsVerify()
                    2 -> sendVerifySms()
                    3 -> toggleVerifyAlarm()
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun runGpsVerify() {
        b.txtVerifyResult.visibility = View.VISIBLE
        if (!Locator.hasPermission(this)) {
            b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_status_err))
            b.txtVerifyResult.text = "Izin lokasi belum aktif. Aktifkan melalui tab Beranda terlebih dahulu."
            return
        }
        b.progressVerify.visibility = View.VISIBLE
        b.btnVerifyDevice.isEnabled = false
        b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_text_secondary))
        b.txtVerifyResult.text = "Memeriksa sinyal GPS perangkat..."

        lifecycleScope.launch {
            try {
                val loc = Locator.current(this@MainActivity)
                val report = Reporter.locationReport(this@MainActivity, loc)
                b.txtVerifyResult.setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (loc != null) R.color.guarddroid_text_primary else R.color.guarddroid_status_warn,
                    )
                )
                b.txtVerifyResult.text = report
                EventLog.append(
                    this@MainActivity,
                    "TEST_GPS",
                    if (loc != null) "Lokasi terbaca (+/-${loc.accuracy.toInt()}m)" else "Sinyal GPS belum tersedia",
                )
                refreshHistory()
            } catch (e: Exception) {
                b.txtVerifyResult.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.guarddroid_status_err))
                b.txtVerifyResult.text = "Gagal memeriksa GPS: ${e.message}"
            } finally {
                b.progressVerify.visibility = View.GONE
                b.btnVerifyDevice.isEnabled = true
            }
        }
    }

    private fun sendVerifySms() {
        b.txtVerifyResult.visibility = View.VISIBLE
        val owner = prefs.ownerNumber
        if (owner.isBlank()) {
            b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_status_err))
            b.txtVerifyResult.text = "Belum ada kontak darurat. Tambahkan nomor tujuan di tab Pengaturan."
            return
        }
        if (!isGranted(Manifest.permission.SEND_SMS)) {
            b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_status_err))
            b.txtVerifyResult.text = "Izin SMS belum aktif. Aktifkan di tab Beranda terlebih dahulu."
            return
        }
        b.progressVerify.visibility = View.VISIBLE
        b.btnVerifyDevice.isEnabled = false
        b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_text_secondary))
        b.txtVerifyResult.text = "Mengirim laporan verifikasi ke $owner..."

        lifecycleScope.launch {
            try {
                val loc = if (Locator.hasPermission(this@MainActivity)) {
                    Locator.current(this@MainActivity)
                } else null
                val body = Reporter.locationReport(this@MainActivity, loc, "[Verifikasi GuardDroid]")
                val res = Reporter.sendSmsDetailed(this@MainActivity, owner, body)
                b.txtVerifyResult.setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (res.sent) R.color.guarddroid_status_ok else R.color.guarddroid_status_err,
                    )
                )
                b.txtVerifyResult.text = if (res.sent) {
                    "Laporan SMS berhasil dikirim ke $owner."
                } else {
                    "Gagal mengirim SMS ke $owner (${res.errorDetail})."
                }
                EventLog.append(
                    this@MainActivity,
                    "TEST_SMS",
                    if (res.sent) "Terkirim ke $owner" else "Gagal: ${res.errorDetail}",
                )
                refreshHistory()
            } catch (e: Exception) {
                b.txtVerifyResult.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.guarddroid_status_err))
                b.txtVerifyResult.text = "Gagal mengirim SMS: ${e.message}"
            } finally {
                b.progressVerify.visibility = View.GONE
                b.btnVerifyDevice.isEnabled = true
            }
        }
    }

    private fun toggleVerifyAlarm() {
        b.txtVerifyResult.visibility = View.VISIBLE
        if (AlarmPlayer.isRinging) {
            AlarmPlayer.stop()
            alarmTestJob?.cancel()
            b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_text_secondary))
            b.txtVerifyResult.text = "Alarm dihentikan."
            return
        }
        b.txtVerifyResult.setTextColor(ContextCompat.getColor(this, R.color.guarddroid_status_warn))
        b.txtVerifyResult.text = "Alarm berbunyi selama 5 detik pada volume maksimal..."
        alarmTestJob = lifecycleScope.launch {
            try {
                AlarmPlayer.ring(this@MainActivity, 5)
                EventLog.append(this@MainActivity, "TEST_RING", "Alarm 5 detik berhasil berbunyi")
                b.txtVerifyResult.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.guarddroid_status_ok))
                b.txtVerifyResult.text = "Alarm selesai dan volume dikembalikan normal."
            } finally {
                refreshHistory()
            }
        }
    }

    // ---- Settings Save ------------------------------------------------------

    private fun populateSettingsFields() {
        b.editCode.setText(prefs.secretCode)
        b.editTrusted.setText(prefs.trustedContacts)
        b.switchPin.isChecked = prefs.pinEnabled
        b.layoutPin.visibility = if (prefs.pinEnabled) View.VISIBLE else View.GONE
        b.editPin.setText(prefs.pin)
        b.switchShizuku.isChecked = prefs.useShizuku
        b.switchRoot.isChecked = prefs.attemptRootData
        b.switchAutoData.isChecked = prefs.autoEnableData
        b.switchAutoLoc.isChecked = prefs.autoEnableLocation
        b.switchAutoWifi.isChecked = prefs.autoEnableWifi
        b.switchStealthWipe.isChecked = prefs.stealthWipeSms
        b.switchBgGuard.isChecked = prefs.backgroundGuardEnabled
        b.switchAntiAirplane.isChecked = prefs.antiAirplaneMode
        b.switchRing.isChecked = prefs.ringEnabled
        b.switchSim.isChecked = prefs.simChangeAlert
        b.switchShutdown.isChecked = prefs.shutdownAlert
        b.switchBoot.isChecked = prefs.bootLocationAlert
        b.switchIntruder.isChecked = prefs.intruderAlert
        b.switchBattery.isChecked = prefs.lowBatteryAlert
    }

    private fun saveSettings() {
        val code = b.editCode.text?.toString().orEmpty().trim()
        val trusted = b.editTrusted.text?.toString().orEmpty().trim()
        val pinEnabled = b.switchPin.isChecked
        val pin = b.editPin.text?.toString().orEmpty().trim()

        b.layoutCode.error = null
        b.layoutPin.error = null

        if (code.length < CommandRouter.MIN_CODE_LEN) {
            b.layoutCode.error = "Minimal ${CommandRouter.MIN_CODE_LEN} karakter"
            b.editCode.requestFocus()
            return
        }
        if (code.any { it.isWhitespace() }) {
            b.layoutCode.error = "Tidak boleh mengandung spasi"
            b.editCode.requestFocus()
            return
        }
        if (pinEnabled && pin.length < 4) {
            b.layoutPin.error = "Minimal 4 karakter atau matikan sakelar PIN"
            b.editPin.requestFocus()
            return
        }
        if (pinEnabled && pin.any { it.isWhitespace() }) {
            b.layoutPin.error = "PIN tidak boleh mengandung spasi"
            b.editPin.requestFocus()
            return
        }

        prefs.secretCode = code
        prefs.trustedContacts = trusted
        prefs.pinEnabled = pinEnabled
        prefs.pin = pin
        prefs.useShizuku = b.switchShizuku.isChecked
        prefs.attemptRootData = b.switchRoot.isChecked
        prefs.autoEnableData = b.switchAutoData.isChecked
        prefs.autoEnableLocation = b.switchAutoLoc.isChecked
        prefs.autoEnableWifi = b.switchAutoWifi.isChecked
        prefs.stealthWipeSms = b.switchStealthWipe.isChecked
        prefs.backgroundGuardEnabled = b.switchBgGuard.isChecked
        prefs.antiAirplaneMode = b.switchAntiAirplane.isChecked
        prefs.ringEnabled = b.switchRing.isChecked
        prefs.simChangeAlert = b.switchSim.isChecked
        prefs.shutdownAlert = b.switchShutdown.isChecked
        prefs.bootLocationAlert = b.switchBoot.isChecked
        prefs.intruderAlert = b.switchIntruder.isChecked
        prefs.lowBatteryAlert = b.switchBattery.isChecked

        SimMonitor.ensureBaseline(this, prefs)
        WatchdogService.sync(this)
        EventLog.append(this, "CONFIG", "Kode & preferensi disimpan")

        val needsContact = (prefs.simChangeAlert || prefs.lowBatteryAlert || prefs.shutdownAlert || prefs.bootLocationAlert) && trusted.isBlank()
        b.txtSaveFeedback.text = if (needsContact) {
            "Perubahan disimpan. Tambahkan minimal 1 kontak darurat agar peringatan otomatis punya nomor tujuan."
        } else {
            "Perubahan berhasil disimpan."
        }
        b.txtSaveFeedback.setTextColor(
            ContextCompat.getColor(
                this,
                if (needsContact) R.color.guarddroid_status_warn else R.color.guarddroid_status_ok,
            )
        )
        b.txtSaveFeedback.visibility = View.VISIBLE
        Toast.makeText(this, "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
        refreshAll()
    }

    private fun copyText(label: String, text: String, toastMsg: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
    }

    private fun copyAllCommandsToClipboard() {
        copyText("Panduan GuardDroid", buildShareableGuideText(), "Panduan perintah disalin")
    }

    private fun activeCodeOrPlaceholder(): String {
        val c = prefs.secretCode.trim()
        return if (c.length >= CommandRouter.MIN_CODE_LEN) c else "KODEANDA"
    }

    // ---- UI Refresh ---------------------------------------------------------

    private fun isGranted(perm: String): Boolean =
        ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun selectableBgRes(): Int {
        val out = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        return out.resourceId
    }

    private fun refreshAll() {
        val smsOk = isGranted(Manifest.permission.RECEIVE_SMS) && isGranted(Manifest.permission.SEND_SMS)
        val fineLocOk = isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val bgLocOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else fineLocOk
        val phoneOk = isGranted(Manifest.permission.READ_PHONE_STATE)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(Manifest.permission.POST_NOTIFICATIONS)
        } else true
        val pm = getSystemService(PowerManager::class.java)
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(packageName) == true
        val adminOn = AdminReceiver.isActive(this)
        val shizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val shizukuAuth = shizukuRunning &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        val code = prefs.secretCode.trim()
        val codeReady = code.length >= CommandRouter.MIN_CODE_LEN

        val okColor = ContextCompat.getColor(this, R.color.guarddroid_status_ok)
        val warnColor = ContextCompat.getColor(this, R.color.guarddroid_status_warn)
        val primaryColor = ContextCompat.getColor(this, R.color.guarddroid_primary)
        val textPrimary = ContextCompat.getColor(this, R.color.guarddroid_text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.guarddroid_text_secondary)
        val dividerColor = ContextCompat.getColor(this, R.color.guarddroid_divider)

        data class TodoItem(val title: String, val subtitle: String, val cta: String, val onClick: () -> Unit)
        val todos = mutableListOf<TodoItem>()
        if (!smsOk) {
            todos += TodoItem("Aktifkan izin SMS", "Diperlukan untuk menerima perintah dan membalas lokasi", "Izinkan") {
                requestSmsPermission()
            }
        }
        if (!fineLocOk || !bgLocOk) {
            todos += TodoItem(
                "Izinkan lokasi sepanjang waktu",
                "Agar lokasi tetap terbaca saat layar HP terkunci",
                if (fineLocOk) "Ubah" else "Izinkan",
            ) { requestLocationPermission() }
        }
        if (!phoneOk) {
            todos += TodoItem("Aktifkan deteksi kartu SIM", "Untuk peringatan ganti SIM dan dukungan Dual-SIM", "Izinkan") {
                requestPhonePermission()
            }
        }
        if (!batteryExempt) {
            todos += TodoItem("Bebaskan dari hemat baterai", "Agar aplikasi tetap siaga saat layar mati", "Atur") {
                requestBatteryExemption()
            }
        }
        if (!codeReady) {
            todos += TodoItem("Buat kode rahasia SMS", "Kata kunci unik untuk melacak HP Anda", "Buat") {
                b.bottomNav.selectedItemId = R.id.nav_settings
                b.editCode.requestFocus()
            }
        }

        if (todos.isEmpty()) {
            b.imgHeroShield.imageTintList = ColorStateList.valueOf(primaryColor)
            b.txtHeroTitle.text = "Perangkat Aman"
            b.txtHeroTitle.setTextColor(okColor)
            b.txtHeroSubtitle.text = if (prefs.rootVerified || shizukuAuth) {
                "Siaga SMS & kontrol penuh aktif"
            } else {
                "Siaga SMS aktif meski tanpa internet"
            }
            b.sectionTodo.visibility = View.GONE
        } else {
            b.imgHeroShield.imageTintList = ColorStateList.valueOf(warnColor)
            b.txtHeroTitle.text = "Lengkapi Setup"
            b.txtHeroTitle.setTextColor(textPrimary)
            b.txtHeroSubtitle.text = "${todos.size} langkah lagi agar siap dilacak"
            b.sectionTodo.visibility = View.VISIBLE
            b.todoListContainer.removeAllViews()
            todos.forEachIndexed { idx, item ->
                b.todoListContainer.addView(buildActionRow(item.title, item.subtitle, item.cta, warnColor, item.onClick))
                if (idx < todos.lastIndex) {
                    b.todoListContainer.addView(buildInsetDivider(dividerColor))
                }
            }
        }

        // Hero status pills
        setStatusPill(
            b.pillWatchdog,
            active = WatchdogService.isRunning,
            label = if (WatchdogService.isRunning) "Siaga Aktif" else "Siaga Off",
            okColor = okColor,
            warnColor = warnColor,
        )
        val privActive = prefs.rootVerified || shizukuAuth
        val privPillText = when {
            prefs.rootVerified -> "Root Penuh"
            shizukuAuth -> "Shizuku"
            else -> "Mode Standar"
        }
        setStatusPill(b.pillRoot, active = privActive, label = privPillText, okColor = okColor, warnColor = warnColor)

        val pendingCount = PendingSmsQueue.count(this)
        val offlineLabel = when {
            pendingCount > 0 -> "$pendingCount Antrean"
            prefs.antiAirplaneMode -> "Anti-Pesawat"
            else -> "Anti-Offline"
        }
        setStatusPill(b.pillOffline, active = pendingCount == 0, label = offlineLabel, okColor = okColor, warnColor = warnColor)

        // 2x2 Quick Status Tiles
        b.valSummaryCode.text = if (codeReady) code else "Atur kode"
        b.valSummaryCode.setTextColor(if (codeReady) textPrimary else warnColor)

        val trustedList = prefs.trustedList()
        b.valSummaryContacts.text = when {
            trustedList.isEmpty() && prefs.pinEnabled -> "Mode PIN"
            trustedList.isEmpty() -> "Tambahkan"
            trustedList.size == 1 && prefs.pinEnabled -> "1 kontak + PIN"
            trustedList.size == 1 -> trustedList.first()
            else -> "${trustedList.size} kontak"
        }
        b.valSummaryContacts.setTextColor(if (trustedList.isNotEmpty() || prefs.pinEnabled) textPrimary else warnColor)

        b.valSummaryRoot.text = when {
            prefs.rootVerified && shizukuAuth -> "Root + Shizuku"
            prefs.rootVerified -> "Root (uid=0)"
            shizukuAuth -> "Shizuku"
            PrivilegedShell.isRootBinaryPresent() -> "Otorisasi"
            else -> "Opsional"
        }
        b.valSummaryRoot.setTextColor(if (privActive) okColor else textSecondary)

        b.valSummaryAdmin.text = if (adminOn) "Aktif" else "Aktifkan"
        b.valSummaryAdmin.setTextColor(if (adminOn) okColor else primaryColor)

        val sim = SimMonitor.inspect(this)
        b.valSummarySim.text = sim.readable

        val cachedFix = LocationCache.get(this)
        if (cachedFix != null) {
            b.valCachedLocation.text = "${LocationCache.ageLabel(cachedFix.timeMs)} (+/-${cachedFix.accuracyM}m)"
            b.valCachedLocation.setTextColor(okColor)
        } else {
            b.valCachedLocation.text = "Ketuk rekam"
            b.valCachedLocation.setTextColor(warnColor)
        }

        val totalChecks = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) 5 else 4
        val activeChecks = listOfNotNull(
            smsOk,
            fineLocOk && bgLocOk,
            phoneOk,
            batteryExempt,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifOk else null,
        ).count { it }
        b.valPermissionsCount.text = "$activeChecks/$totalChecks aktif"
        b.valPermissionsCount.setTextColor(if (activeChecks == totalChecks) okColor else warnColor)

        val secureSettingsGranted = PrivilegedShell.hasWriteSecureSettings(this)
        val shizukuUid = if (shizukuAuth) PrivilegedShell.getShizukuUid() else -1
        val rootReady = prefs.rootVerified || PrivilegedShell.isRootBinaryPresent()
        setStatusPill(
            b.badgeRootState,
            active = privActive || secureSettingsGranted,
            label = when {
                prefs.rootVerified && shizukuAuth -> "Root + Shizuku Aktif"
                prefs.rootVerified -> "Root Penuh (uid=0)"
                shizukuAuth && shizukuUid == 0 -> "Shizuku Root (uid=0)"
                shizukuAuth -> "Shizuku Aktif (uid=$shizukuUid)"
                secureSettingsGranted -> "Izin Permanen Aktif"
                PrivilegedShell.isRootBinaryPresent() -> "Root Terdeteksi"
                else -> "Belum Aktif"
            },
            okColor = okColor,
            warnColor = warnColor,
        )
        b.txtShizukuStatusAdv.text = when {
            prefs.rootVerified ->
                "Root penuh aktif: menyalakan GPS, Data, Wi-Fi & mematikan Mode Pesawat walau Wi-Fi mati atau HP direstart."
            shizukuAuth ->
                "Shizuku aktif (tahan Wi-Fi mati jika dijalankan lewat kabel USB PC, bukan Wireless Debugging)."
            secureSettingsGranted ->
                "Shizuku sedang berhenti, tetapi izin permanen WRITE_SECURE_SETTINGS tetap aktif sebagai cadangan lokasi."
            shizukuRunning ->
                "Shizuku berjalan. Ketuk Hubungkan Shizuku untuk memberi akses."
            PrivilegedShell.isRootBinaryPresent() ->
                "Biner su ditemukan. Ketuk Otorisasi Root (aktifkan juga di Superuser KernelSU/APatch/Magisk)."
            else ->
                "Aktifkan Root atau Shizuku agar GPS, Data, Wi-Fi & Mode Pesawat bisa dikendalikan penuh dari SMS."
        }
        b.btnShizukuConnect.text = if (shizukuAuth) "Shizuku Terhubung" else "Hubungkan Shizuku"
        b.btnShizukuConnect.isEnabled = !shizukuAuth
        b.btnTestRoot.text = if (prefs.rootVerified) "Uji Ulang Root" else "Otorisasi Root"
        val anyPermMissing = activeChecks < totalChecks
        b.btnShizukuGrant.visibility = if ((shizukuAuth || rootReady) && anyPermMissing) View.VISIBLE else View.GONE

        refreshCommandRows()
        refreshHistory()
    }

    private fun setStatusPill(view: TextView, active: Boolean, label: String, okColor: Int, warnColor: Int) {
        view.text = label
        view.setBackgroundResource(if (active) R.drawable.bg_pill_ok else R.drawable.bg_pill_warn)
        view.setTextColor(if (active) okColor else warnColor)
    }

    private fun refreshCommandRows() {
        val code = activeCodeOrPlaceholder()
        val hasPin = prefs.pinEnabled && prefs.pin.trim().length >= 4
        b.togglePinCopyMode.visibility = if (hasPin) View.VISIBLE else View.GONE
        val usePinPrefix = hasPin && b.togglePinCopyMode.checkedButtonId == R.id.btnCopyWithPin
        val prefix = if (usePinPrefix) "$code ${prefs.pin.trim()}" else code

        val rootCommands = listOf(
            Triple(prefix, "Lacak lokasi & rute Google Maps", "Lokasi sekarang"),
            Triple("$prefix WAKE", "Paksa nyalakan GPS, Data, Wi-Fi & lokasi baru", "Kontrol penuh"),
            Triple("$prefix TRACK", "Lacak berkala tiap 2 menit (10x)", "Pelacakan"),
            Triple("$prefix LOC ON", "Nyalakan GPS jarak jauh", "GPS"),
            Triple("$prefix DATA ON", "Nyalakan Data seluler", "Data"),
            Triple("$prefix WIFI ON", "Nyalakan Wi-Fi", "Wi-Fi"),
            Triple("$prefix AIRPLANE OFF", "Matikan Mode Pesawat", "Mode Pesawat"),
        )
        val emergencyCommands = listOf(
            Triple("$prefix RING", "Bunyikan alarm keras 30 detik", "Alarm"),
            Triple("$prefix FLASH", "Kedipkan senter SOS 20 detik", "Senter"),
            Triple("$prefix LOCK", "Kunci layar HP sekarang", "Kunci"),
            Triple("$prefix MSG HP ini hilang", "Tampilkan pesan + tombol panggil", "Pesan"),
            Triple("$prefix STOP", "Matikan alarm, senter & tracking", "Stop"),
            Triple("$prefix STATUS", "Cek baterai, GPS, Root & SIM", "Status"),
        )

        val dividerColor = ContextCompat.getColor(this, R.color.guarddroid_divider)

        b.commandRootContainer.removeAllViews()
        rootCommands.forEachIndexed { idx, (sms, desc, title) ->
            b.commandRootContainer.addView(buildCommandPillRow(sms, desc, title))
            if (idx < rootCommands.lastIndex) {
                b.commandRootContainer.addView(buildInsetDivider(dividerColor))
            }
        }

        b.commandRowsContainer.removeAllViews()
        emergencyCommands.forEachIndexed { idx, (sms, desc, title) ->
            b.commandRowsContainer.addView(buildCommandPillRow(sms, desc, title))
            if (idx < emergencyCommands.lastIndex) {
                b.commandRowsContainer.addView(buildInsetDivider(dividerColor))
            }
        }

        if (hasPin) {
            b.txtPinNote.visibility = View.VISIBLE
            b.txtPinNote.text = if (usePinPrefix) {
                "Mode HP Lain (+PIN) aktif: teks di bawah sudah menyertakan PIN ${prefs.pin.trim()} untuk dikirim dari HP teman."
            } else {
                "Untuk HP teman (belum terdaftar), pilih tab 'HP Lain (+PIN)' di atas agar PIN ikut tersalin."
            }
        } else {
            b.txtPinNote.visibility = View.GONE
        }
    }

    private fun buildCommandPillRow(sms: String, desc: String, label: String): LinearLayout {
        val textPrimary = ContextCompat.getColor(this, R.color.guarddroid_text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.guarddroid_text_secondary)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBgRes())
            setOnClickListener { copyText(label, sms, "Disalin: $sms") }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        }

        val pill = TextView(this).apply {
            text = sms
            setTextColor(textPrimary)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_code_pill)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val descView = TextView(this).apply {
            text = desc
            setTextColor(textSecondary)
            textSize = 12.5f
            setPadding(0, dp(5), 0, 0)
        }

        col.addView(pill)
        col.addView(descView)

        val copyIcon = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_copy)
            contentDescription = "Salin $sms"
            imageTintList = ColorStateList.valueOf(textSecondary)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        }

        row.addView(col)
        row.addView(copyIcon)
        return row
    }

    private fun refreshHistory() {
        val entries = EventLog.entries(this)
        val textPrimary = ContextCompat.getColor(this, R.color.guarddroid_text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.guarddroid_text_secondary)
        val dividerColor = ContextCompat.getColor(this, R.color.guarddroid_divider)

        b.historyListContainer.removeAllViews()
        if (entries.isEmpty()) {
            b.btnClearHistory.isEnabled = false
            val empty = TextView(this).apply {
                text = "Belum ada aktivitas. Perintah SMS dan peringatan otomatis akan tampil di sini."
                setTextColor(textSecondary)
                textSize = 13f
                setPadding(dp(20), dp(16), dp(20), dp(16))
            }
            b.historyListContainer.addView(empty)
            return
        }

        b.btnClearHistory.isEnabled = true
        entries.take(10).forEachIndexed { idx, entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(12))
            }
            val top = TextView(this).apply {
                text = entry.humanTitle()
                setTextColor(textPrimary)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
            }
            val sub = TextView(this).apply {
                text = "${entry.formattedTime()}  •  ${entry.detail}"
                setTextColor(textSecondary)
                textSize = 12.5f
                setPadding(0, dp(2), 0, 0)
            }
            row.addView(top)
            row.addView(sub)
            b.historyListContainer.addView(row)
            if (idx < minOf(entries.size, 10) - 1) {
                b.historyListContainer.addView(buildInsetDivider(dividerColor))
            }
        }
    }

    private fun buildActionRow(
        title: String,
        subtitle: String,
        cta: String,
        ctaColor: Int,
        onClick: () -> Unit,
    ): LinearLayout {
        val textPrimary = ContextCompat.getColor(this, R.color.guarddroid_text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.guarddroid_text_secondary)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(62)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBgRes())
            setOnClickListener { onClick() }
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        }
        val titleView = TextView(this).apply {
            text = title
            setTextColor(textPrimary)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        }
        val subView = TextView(this).apply {
            text = subtitle
            setTextColor(textSecondary)
            textSize = 13f
            setPadding(0, dp(2), 0, 0)
        }
        textCol.addView(titleView)
        textCol.addView(subView)

        val ctaView = TextView(this).apply {
            text = cta
            setTextColor(ctaColor)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        }

        row.addView(textCol)
        row.addView(ctaView)
        return row
    }

    private fun buildInsetDivider(color: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            marginStart = dp(20)
        }
        setBackgroundColor(color)
    }

    companion object {
        private const val SHIZUKU_REQ = 1001
    }
}
