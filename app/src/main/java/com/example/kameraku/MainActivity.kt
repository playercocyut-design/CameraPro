package com.example.kameraku

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Tahap 3 (revisi): Foto Live memakai Pratinjau + Video saja,
// lalu foto diambil dari bingkai di tengah klip.
class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var btnShutter: ImageButton
    private lateinit var btnFlash: TextView
    private lateinit var btnMode: TextView
    private lateinit var btnDurasi: TextView
    private lateinit var tvInfo: TextView
    private lateinit var tvPesan: TextView

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var selektor: CameraSelector? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var rekaman: Recording? = null
    private var orientationListener: OrientationEventListener? = null

    private var modeFlash = ImageCapture.FLASH_MODE_OFF
    private var mode = MODE_FOTO
    private val modeVideo: Boolean get() = mode == MODE_VIDEO
    private val modeLive: Boolean get() = mode == MODE_LIVE
    private var videoGagal = false
    private var liveGagal = false

    private var sedangRekam = false
    private var kualitasDidukung: List<Quality> = emptyList()
    private var infoKualitas = ""

    // Keadaan Foto Live
    private var faseLive = FASE_DIAM
    private val sedangLive: Boolean get() = faseLive != FASE_DIAM
    private var durasiLive = 3
    private var flashLive = true
    private var namaLive = ""
    private var liveDihentikan = false

    private var sudahMintaIzin = false
    private var sedangMemulai = false

    private val handler = Handler(Looper.getMainLooper())

    private val sembunyikanPesan = Runnable {
        tvPesan.visibility = View.GONE
    }
    private val rekamLiveRunnable = Runnable { rekamLive() }
    private val hentikanLiveRunnable = Runnable { akhiriRekamLive() }

    // Dipanggil Android setelah pemilik HP menjawab dialog izin.
    private val peminta = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        cobaMulai()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        btnShutter = findViewById(R.id.btnShutter)
        btnFlash = findViewById(R.id.btnFlash)
        btnMode = findViewById(R.id.btnMode)
        btnDurasi = findViewById(R.id.btnDurasi)
        tvInfo = findViewById(R.id.tvInfo)
        tvPesan = findViewById(R.id.tvPesan)

        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        btnShutter.isEnabled = false
        btnFlash.visibility = View.GONE
        btnMode.visibility = View.GONE
        btnDurasi.visibility = View.GONE
        tvInfo.visibility = View.GONE
        perbaruiTeksFlash()
        perbaruiTeksDurasi()

        btnShutter.setOnClickListener { tekanShutter() }
        btnFlash.setOnClickListener { gantiModeFlash() }
        btnMode.setOnClickListener { gantiMode() }
        btnDurasi.setOnClickListener { gantiDurasi() }

        // Agar foto dan video tetap tegak walau HP diputar ke samping.
        orientationListener =
            object : OrientationEventListener(this@MainActivity) {
                override fun onOrientationChanged(orientation: Int) {
                    if (orientation ==
                        OrientationEventListener.ORIENTATION_UNKNOWN
                    ) return
                    val rotasi = when (orientation) {
                        in 45..134 -> Surface.ROTATION_270
                        in 135..224 -> Surface.ROTATION_180
                        in 225..314 -> Surface.ROTATION_90
                        else -> Surface.ROTATION_0
                    }
                    imageCapture?.targetRotation = rotasi
                    videoCapture?.setTargetRotation(rotasi)
                }
            }
    }

    override fun onStart() {
        super.onStart()
        orientationListener?.let {
            if (it.canDetectOrientation()) it.enable()
        }
    }

    override fun onStop() {
        super.onStop()
        orientationListener?.disable()
        // Masih menunggu lampu: batalkan, belum ada yang direkam.
        if (faseLive == FASE_BERSIAP) akhiriLive(null)
        // Kalau aplikasi ditinggalkan saat merekam, hentikan rapi
        // agar file video tidak rusak.
        if (sedangRekam) {
            handler.removeCallbacks(hentikanLiveRunnable)
            liveDihentikan = true
            rekaman?.stop()
        }
        if (sedangLive) matikanTorch()
    }

    override fun onResume() {
        super.onResume()
        cobaMulai()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }

    // ---------- Izin ----------

    // Izin yang WAJIB: kamera (dan penyimpanan di Android 9 ke bawah).
    private fun izinWajib(): Array<String> {
        val izin = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            izin.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return izin.toTypedArray()
    }

    private fun adaMikrofon(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    private fun izinMicDiberikan(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    // Yang ditanyakan ke pemilik HP: izin wajib + mikrofon (kalau HP punya).
    private fun izinYangDiminta(): Array<String> {
        val daftar = izinWajib().toMutableList()
        if (adaMikrofon()) daftar.add(Manifest.permission.RECORD_AUDIO)
        return daftar.toTypedArray()
    }

    private fun semuaIzinAda(): Boolean = izinWajib().all {
        ContextCompat.checkSelfPermission(this, it) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun tampilkanIzinDitolak() {
        btnShutter.isEnabled = false
        tampilkanPesan(
            "Aplikasi butuh izin Kamera (dan Penyimpanan di Android 9 " +
                "ke bawah). Ketuk pesan ini, pilih Izin, lalu aktifkan.",
            tetap = true
        )
        tvPesan.setOnClickListener { bukaPengaturanAplikasi() }
    }

    private fun bukaPengaturanAplikasi() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null)
                )
            )
        } catch (e: Exception) {
            tampilkanPesan("Buka manual: Pengaturan > Aplikasi > KameraKu > Izin")
        }
    }

    // ---------- Kamera ----------

    private fun cobaMulai() {
        if (!semuaIzinAda()) {
            if (!sudahMintaIzin) {
                sudahMintaIzin = true
                peminta.launch(izinYangDiminta())
            } else {
                tampilkanIzinDitolak()
            }
            return
        }
        if (camera != null || sedangMemulai) return
        sedangMemulai = true

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener(Runnable {
            sedangMemulai = false
            try {
                cameraProvider = future.get()
                pasangKamera()
            } catch (e: Exception) {
                tampilkanPesan("Kamera gagal dimulai. Coba buka ulang aplikasi.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun pilihKamera(provider: ProcessCameraProvider): CameraSelector? {
        return when {
            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                CameraSelector.DEFAULT_BACK_CAMERA
            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                CameraSelector.DEFAULT_FRONT_CAMERA
            else -> {
                tampilkanPesan("HP ini tidak punya kamera yang bisa dipakai.")
                null
            }
        }
    }

    // Memasang kamera sesuai mode (foto, video, atau live).
    private fun pasangKamera() {
        val provider = cameraProvider ?: return
        try {
            val pilihan = selektor ?: pilihKamera(provider) ?: return
            selektor = pilihan
            bersihkanPesan()

            val berhasil = when (mode) {
                MODE_VIDEO -> pasangVideo(provider, pilihan)
                MODE_LIVE -> pasangLive(provider, pilihan)
                else -> pasangFoto(provider, pilihan)
            }

            // Kalau mode video/live gagal, kembali ke mode foto
            // dan tandai mode itu tidak tersedia di HP ini.
            if (!berhasil && mode != MODE_FOTO) {
                val asal = mode
                if (asal == MODE_VIDEO) videoGagal = true else liveGagal = true
                mode = MODE_FOTO
                if (pasangFoto(provider, pilihan)) {
                    tampilkanPesan(
                        if (asal == MODE_LIVE) {
                            "Mode Live gagal dibuka di HP ini. " +
                                "Kembali ke mode foto."
                        } else {
                            "Mode video gagal dibuka. Kembali ke mode foto."
                        }
                    )
                }
            }
        } catch (e: Exception) {
            tampilkanPesan("Gagal membuka kamera: ${e.message ?: "tidak diketahui"}")
        }
        perbaruiTampilan()
    }

    private fun pasangFoto(
        provider: ProcessCameraProvider,
        pilihan: CameraSelector
    ): Boolean {
        return try {
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            provider.unbindAll()
            val cam = provider.bindToLifecycle(this, pilihan, preview, capture)
            camera = cam
            imageCapture = capture
            videoCapture = null

            modeFlash = ImageCapture.FLASH_MODE_OFF
            capture.flashMode = modeFlash

            hitungKualitas(cam.cameraInfo)
            true
        } catch (e: Exception) {
            camera = null
            imageCapture = null
            videoCapture = null
            tampilkanPesan("Gagal membuka kamera: ${e.message ?: "tidak diketahui"}")
            false
        }
    }

    // ---------- Video ----------

    // Mencari tahu kualitas video apa saja yang didukung HP ini.
    private fun hitungKualitas(info: CameraInfo) {
        kualitasDidukung = try {
            val didukung = Recorder.getVideoCapabilities(info)
                .getSupportedQualities(DynamicRange.SDR)
            listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
                .filter { didukung.contains(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    // Memilih frame rate 30 fps jika kamera mendukungnya.
    private fun pilihRentangFps(info: CameraInfo?): Range<Int>? {
        if (info == null) return null
        return try {
            val semua = info.supportedFrameRateRanges
            semua.firstOrNull { it.lower == 30 && it.upper == 30 }
                ?: semua.filter { it.upper == 30 }.maxByOrNull { it.lower }
        } catch (e: Exception) {
            null
        }
    }

    private fun namaKualitas(q: Quality): String = when (q) {
        Quality.UHD -> "4K"
        Quality.FHD -> "1080p"
        Quality.HD -> "720p"
        Quality.SD -> "480p"
        else -> "kualitas lain"
    }

    // Memasang Pratinjau + Video (dipakai mode Video dan mode Live).
    // Mencoba kualitas sesuai urutan daftar, dengan 30 fps lalu tanpa
    // pengaturan fps. Hasil: kualitas yang berhasil, atau null.
    private fun pasangPratinjauVideo(
        provider: ProcessCameraProvider,
        pilihan: CameraSelector,
        daftar: List<Quality>
    ): Quality? {
        val rentangFps = pilihRentangFps(camera?.cameraInfo)
        val percobaanFps: List<Range<Int>?> =
            if (rentangFps != null) listOf(rentangFps, null) else listOf(null)

        for (q in daftar) {
            for (fps in percobaanFps) {
                try {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(q))
                        .build()
                    val builder = VideoCapture.Builder(recorder)
                    if (fps != null) builder.setTargetFrameRate(fps)
                    val vc = builder.build()

                    val preview = Preview.Builder().build()
                    preview.setSurfaceProvider(previewView.surfaceProvider)

                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(this, pilihan, preview, vc)
                    camera = cam
                    videoCapture = vc
                    imageCapture = null

                    val teksFps = when {
                        fps == null -> ""
                        fps.lower == fps.upper -> " • ${fps.upper} fps"
                        else -> " • ${fps.lower}-${fps.upper} fps"
                    }
                    infoKualitas = namaKualitas(q) + teksFps
                    return q
                } catch (e: Exception) {
                    // Gagal: coba pilihan berikutnya.
                }
            }
        }
        return null
    }

    // Mode Video: mencoba 4K dulu. Kalau gagal, 1080p, 720p, lalu 480p.
    private fun pasangVideo(
        provider: ProcessCameraProvider,
        pilihan: CameraSelector
    ): Boolean {
        val q = pasangPratinjauVideo(provider, pilihan, kualitasDidukung)
            ?: return false
        if (q != Quality.UHD) {
            val sebab = if (kualitasDidukung.contains(Quality.UHD)) {
                "4K gagal dibuka di HP ini"
            } else {
                "HP ini tidak mendukung video 4K"
            }
            tampilkanPesan("$sebab. Memakai ${namaKualitas(q)}.")
        }
        return true
    }

    // ---------- Foto Live: pemasangan kamera ----------

    // Foto Live memakai Pratinjau + Video saja, sama persis seperti
    // mode Video. Foto diambil dari bingkai di tengah klip.
    // Kualitas klip: 1080p, lalu 720p, lalu 480p (4K tidak dipakai).
    private fun pasangLive(
        provider: ProcessCameraProvider,
        pilihan: CameraSelector
    ): Boolean {
        val daftar = kualitasDidukung.filter { it != Quality.UHD }
        val q = pasangPratinjauVideo(provider, pilihan, daftar)
            ?: return false
        infoKualitas = "Live • $infoKualitas"
        if (q != Quality.FHD) {
            tampilkanPesan("Klip Live memakai ${namaKualitas(q)}.")
        }
        return true
    }

    // ---------- Mode dan tombol rana ----------

    // Daftar mode yang bisa dipakai di HP ini.
    private fun daftarMode(): List<Int> {
        val daftar = mutableListOf(MODE_FOTO)
        if (kualitasDidukung.isNotEmpty()) {
            if (!videoGagal) daftar.add(MODE_VIDEO)
            if (!liveGagal) daftar.add(MODE_LIVE)
        }
        return daftar
    }

    private fun gantiMode() {
        if (sedangRekam || sedangLive) return
        val daftar = daftarMode()
        if (daftar.size < 2) {
            tampilkanPesan("HP ini tidak mendukung rekam video.")
            return
        }
        val urutan = daftar.indexOf(mode)
        mode = daftar[(urutan + 1) % daftar.size]
        pasangKamera()
    }

    private fun tekanShutter() {
        when (mode) {
            MODE_VIDEO -> if (sedangRekam) hentikanRekam() else mulaiRekam()
            MODE_LIVE -> if (!sedangLive) mulaiLive()
            else -> ambilFoto()
        }
    }

    // ---------- Rekam video (dipakai mode Video dan Live) ----------

    // Mencoba merekam dengan suara. Kalau gagal, coba tanpa suara.
    // Hasilnya: rekaman (atau null) dan apakah suara aktif.
    private fun mulaiRekamanAman(
        vc: VideoCapture<Recorder>,
        opsi: MediaStoreOutputOptions,
        pendengar: (VideoRecordEvent) -> Unit
    ): Pair<Recording?, Boolean> {
        val bisaSuara = adaMikrofon() && izinMicDiberikan()
        if (bisaSuara) {
            try {
                return Pair(buatRekaman(vc, opsi, true, pendengar), true)
            } catch (e: Exception) {
                // Lanjut: coba tanpa suara.
            }
        }
        return try {
            Pair(buatRekaman(vc, opsi, false, pendengar), false)
        } catch (e: Exception) {
            Pair(null, false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun buatRekaman(
        vc: VideoCapture<Recorder>,
        opsi: MediaStoreOutputOptions,
        pakaiSuara: Boolean,
        pendengar: (VideoRecordEvent) -> Unit
    ): Recording {
        var tunda = vc.output.prepareRecording(this, opsi)
        if (pakaiSuara) tunda = tunda.withAudioEnabled()
        return tunda.start(ContextCompat.getMainExecutor(this)) { event ->
            pendengar(event)
        }
    }

    private fun mulaiRekam() {
        val vc = videoCapture
        if (vc == null) {
            tampilkanPesan("Kamera video belum siap, tunggu sebentar.")
            return
        }

        val waktu = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date())
        val nilai = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_$waktu")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/KameraKu")
            }
        }
        val opsi = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(nilai).build()

        val (hasil, suaraAktif) = mulaiRekamanAman(vc, opsi) { e ->
            tanganiEvent(e)
        }

        if (hasil == null) {
            tampilkanPesan("Gagal mulai merekam video.")
            return
        }

        rekaman = hasil
        sedangRekam = true
        tvInfo.text = "● REC 00:00"
        perbaruiTampilan()

        if (!suaraAktif) {
            val alasan = when {
                !adaMikrofon() -> "HP ini tidak punya mikrofon."
                !izinMicDiberikan() -> "Izin Mikrofon belum diberikan."
                else -> "Mikrofon tidak bisa dipakai."
            }
            tampilkanPesan("$alasan Video direkam tanpa suara.")
        }
    }

    private fun hentikanRekam() {
        btnShutter.isEnabled = false
        rekaman?.stop()
    }

    // Dipanggil CameraX setiap ada kabar dari rekaman video biasa.
    private fun tanganiEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Status -> {
                val detik = event.recordingStats.recordedDurationNanos /
                    1_000_000_000L
                tvInfo.text = String.format(
                    Locale.US, "● REC %02d:%02d", detik / 60, detik % 60
                )
            }
            is VideoRecordEvent.Finalize -> {
                rekaman = null
                sedangRekam = false
                if (event.hasError()) {
                    if (event.error ==
                        VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA
                    ) {
                        tampilkanPesan("Rekaman terlalu singkat, tidak disimpan.")
                    } else {
                        tampilkanPesan("Rekaman gagal (kode ${event.error}).")
                    }
                } else {
                    tampilkanPesan("Video tersimpan di galeri.")
                }
                perbaruiTampilan()
            }
            else -> {}
        }
    }

    // ---------- Foto Live: proses ----------

    private fun durasiMs(): Long =
        durasiLive.coerceIn(1, DURASI_MAKS) * 1000L

    // Tombol oranye ditekan.
    private fun mulaiLive() {
        if (videoCapture == null) {
            tampilkanPesan("Kamera belum siap, tunggu sebentar.")
            return
        }
        val waktu = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date())
        namaLive = "LIVE_$waktu"
        liveDihentikan = false
        faseLive = FASE_BERSIAP
        bersihkanPesan()
        perbaruiTampilan()

        if (flashLive && adaLampu()) {
            // Lampu dinyalakan dulu, setengah detik kemudian baru merekam,
            // agar awal klip tidak gelap.
            tvInfo.text = "Menyalakan lampu…"
            nyalakanTorch()
            handler.postDelayed(rekamLiveRunnable, JEDA_LAMPU_MS)
        } else {
            rekamLive()
        }
    }

    // Mulai merekam klip Foto Live.
    private fun rekamLive() {
        if (faseLive != FASE_BERSIAP) return
        val vc = videoCapture
        if (vc == null) {
            akhiriLive("Kamera belum siap, tunggu sebentar.")
            return
        }

        val nilai = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, namaLive)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/KameraKu")
            }
        }
        val opsi = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(nilai).build()

        val (hasil, suaraAktif) = mulaiRekamanAman(vc, opsi) { e ->
            tanganiEventLive(e)
        }
        if (hasil == null) {
            akhiriLive("Gagal mulai merekam Foto Live.", tetap = true)
            return
        }

        rekaman = hasil
        sedangRekam = true
        faseLive = FASE_REKAM
        tvInfo.text = "● LIVE 0 / $durasiLive dtk"
        // Pengaman: rekaman tetap dihentikan walau kabar "mulai" tidak datang.
        handler.postDelayed(
            hentikanLiveRunnable, durasiMs() + JEDA_PENGAMAN_MS
        )

        if (!suaraAktif) {
            tampilkanPesan("Klip direkam tanpa suara (mikrofon tidak tersedia).")
        }
    }

    // Dipanggil CameraX setiap ada kabar dari rekaman Foto Live.
    private fun tanganiEventLive(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                // Rekaman benar-benar mulai: hentikan setelah durasi habis.
                handler.removeCallbacks(hentikanLiveRunnable)
                handler.postDelayed(hentikanLiveRunnable, durasiMs())
            }
            is VideoRecordEvent.Status -> {
                if (!liveDihentikan) {
                    val detik = event.recordingStats.recordedDurationNanos /
                        1_000_000_000L
                    tvInfo.text = "● LIVE $detik / $durasiLive dtk"
                }
            }
            is VideoRecordEvent.Finalize -> {
                rekaman = null
                sedangRekam = false
                handler.removeCallbacks(hentikanLiveRunnable)
                matikanTorch()
                prosesHasilLive(event.outputResults.outputUri, event.error)
            }
            else -> {}
        }
    }

    // Waktu klip habis: hentikan rekaman.
    private fun akhiriRekamLive() {
        if (liveDihentikan) return
        liveDihentikan = true
        rekaman?.stop()
        tvInfo.text = "Menyimpan…"
    }

    // Klip selesai: periksa klip, ambil bingkai tengahnya, simpan sebagai
    // foto. Pekerjaan berat dijalankan di thread terpisah.
    private fun prosesHasilLive(uri: Uri, kode: Int) {
        faseLive = FASE_SIMPAN
        tvInfo.text = "Menyimpan…"
        val nama = namaLive
        Thread {
            var klipOk = false
            var fotoOk = false
            try {
                val adaFile = uri != Uri.EMPTY
                val hasilBaca: Pair<Boolean, Bitmap?> =
                    if (adaFile) bacaKlip(uri) else Pair(false, null)
                val bisaDibaca = hasilBaca.first
                val bingkai = hasilBaca.second

                // Beberapa kode error tetap menghasilkan file yang utuh,
                // jadi klip dinilai dari isinya, bukan dari kodenya saja.
                klipOk = adaFile &&
                    (kode == VideoRecordEvent.Finalize.ERROR_NONE || bisaDibaca)

                // Klip yang rusak dihapus agar tidak mengotori galeri.
                if (adaFile && !klipOk) hapusDariGaleri(uri)

                if (klipOk && bingkai != null) {
                    fotoOk = simpanFoto(bingkai, nama)
                }
                bingkai?.recycle()
            } catch (e: Throwable) {
                // Hasil tetap dilaporkan lewat pesan di bawah.
            }

            val pesan = when {
                klipOk && fotoOk ->
                    "Foto Live tersimpan: 1 klip + 1 foto di galeri."
                klipOk -> "Klip tersimpan, tetapi foto gagal dibuat."
                else -> "Foto Live gagal (kode $kode: ${artiKode(kode)})."
            }
            val gagal = !(klipOk && fotoOk)
            runOnUiThread { akhiriLive(pesan, tetap = gagal) }
        }.start()
    }

    // Membuka klip: memastikan klip bisa dibaca, lalu mengambil satu
    // bingkai dari tengahnya. Hasil: (bisa dibaca?, bingkai atau null).
    private fun bacaKlip(uri: Uri): Pair<Boolean, Bitmap?> {
        val pengambil = MediaMetadataRetriever()
        return try {
            pengambil.setDataSource(this, uri)
            val durasiKlip = pengambil
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val tengahUs = durasiKlip * 1000L / 2
            val bingkai = ambilBingkai(
                pengambil, tengahUs, MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: ambilBingkai(
                pengambil, tengahUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: ambilBingkai(
                pengambil, 0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            )
            Pair(durasiKlip > 0 || bingkai != null, bingkai)
        } catch (e: Exception) {
            Pair(false, null)
        } finally {
            try {
                pengambil.release()
            } catch (e: Exception) {
                // diabaikan
            }
        }
    }

    private fun ambilBingkai(
        pengambil: MediaMetadataRetriever,
        waktuUs: Long,
        opsi: Int
    ): Bitmap? = try {
        pengambil.getFrameAtTime(waktuUs, opsi)
    } catch (e: Throwable) {
        null
    }

    // Menyimpan bitmap sebagai JPEG di Pictures/KameraKu.
    private fun simpanFoto(bitmap: Bitmap, nama: String): Boolean {
        val nilai = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$nama.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/KameraKu")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uriFoto = try {
            contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, nilai
            )
        } catch (e: Exception) {
            null
        }
        if (uriFoto == null) return false

        var tersimpan = false
        try {
            contentResolver.openOutputStream(uriFoto)?.use { keluaran ->
                tersimpan = bitmap.compress(
                    Bitmap.CompressFormat.JPEG, 95, keluaran
                )
            }
        } catch (e: Throwable) {
            tersimpan = false
        }

        if (!tersimpan) {
            hapusDariGaleri(uriFoto)
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val selesai = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                contentResolver.update(uriFoto, selesai, null, null)
            } catch (e: Exception) {
                // Foto sudah tertulis; diabaikan.
            }
        }
        return true
    }

    private fun hapusDariGaleri(uri: Uri) {
        try {
            contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            // diabaikan
        }
    }

    // Arti singkat kode error rekaman, agar mudah dilaporkan.
    private fun artiKode(kode: Int): String = when (kode) {
        VideoRecordEvent.Finalize.ERROR_NONE -> "file klip tidak ada"
        VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "memori HP penuh"
        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ->
            "kamera berhenti mengirim gambar"
        VideoRecordEvent.Finalize.ERROR_INVALID_OUTPUT_OPTIONS ->
            "lokasi simpan ditolak"
        VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED -> "encoder video gagal"
        VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR -> "perekam bermasalah"
        VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ->
            "tidak ada gambar terekam"
        else -> "lainnya"
    }

    // Semua selesai: kembalikan layar ke keadaan siap.
    private fun akhiriLive(pesan: String?, tetap: Boolean = false) {
        handler.removeCallbacks(rekamLiveRunnable)
        handler.removeCallbacks(hentikanLiveRunnable)
        faseLive = FASE_DIAM
        sedangRekam = false
        rekaman = null
        matikanTorch()
        if (pesan != null) tampilkanPesan(pesan, tetap)
        perbaruiTampilan()
    }

    private fun gantiDurasi() {
        if (sedangLive) return
        durasiLive = if (durasiLive >= DURASI_MAKS) 1 else durasiLive + 1
        perbaruiTeksDurasi()
    }

    private fun perbaruiTeksDurasi() {
        btnDurasi.text = "Durasi: $durasiLive dtk"
    }

    // ---------- Flash ----------

    private fun adaLampu(): Boolean =
        camera?.cameraInfo?.hasFlashUnit() == true

    private fun nyalakanTorch() {
        try {
            if (adaLampu()) camera?.cameraControl?.enableTorch(true)
        } catch (e: Exception) {
            // Lampu tidak bisa dinyalakan: klip tetap direkam.
        }
    }

    private fun matikanTorch() {
        try {
            if (adaLampu()) camera?.cameraControl?.enableTorch(false)
        } catch (e: Exception) {
            // diabaikan
        }
    }

    private fun gantiModeFlash() {
        if (modeVideo || sedangLive) return
        if (!adaLampu()) return

        // Mode Live: tombol ini hanya menyalakan/mematikan lampu (torch).
        if (modeLive) {
            flashLive = !flashLive
            perbaruiTeksFlash()
            return
        }

        modeFlash = when (modeFlash) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = modeFlash
        perbaruiTeksFlash()
    }

    private fun perbaruiTeksFlash() {
        btnFlash.text = when {
            modeLive && flashLive -> "Flash: Nyala"
            modeLive -> "Flash: Mati"
            modeFlash == ImageCapture.FLASH_MODE_AUTO -> "Flash: Auto"
            modeFlash == ImageCapture.FLASH_MODE_ON -> "Flash: Nyala"
            else -> "Flash: Mati"
        }
    }

    // ---------- Foto ----------

    private fun ambilFoto() {
        if (mode != MODE_FOTO) return
        val capture = imageCapture
        if (capture == null) {
            tampilkanPesan("Kamera belum siap, tunggu sebentar.")
            return
        }

        val waktu = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date())
        val nilai = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "FOTO_$waktu.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/KameraKu")
            }
        }
        val opsi = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            nilai
        ).build()

        btnShutter.isEnabled = false
        try {
            capture.takePicture(
                opsi,
                ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(
                        hasil: ImageCapture.OutputFileResults
                    ) {
                        btnShutter.isEnabled = true
                        tampilkanPesan("Foto tersimpan di galeri.")
                    }

                    override fun onError(exc: ImageCaptureException) {
                        btnShutter.isEnabled = true
                        tampilkanPesan("Gagal menyimpan foto: ${exc.message}")
                    }
                }
            )
        } catch (e: Exception) {
            btnShutter.isEnabled = true
            tampilkanPesan("Gagal mengambil foto: ${e.message}")
        }
    }

    // ---------- Tampilan ----------

    // Menyesuaikan semua tombol dengan keadaan sekarang.
    private fun perbaruiTampilan() {
        val kameraSiap = camera != null
        val sibuk = sedangRekam || sedangLive

        // Flash: tidak di mode video, dan hanya jika HP punya lampu flash.
        val adaFlash = !modeVideo && adaLampu()
        btnFlash.visibility = if (adaFlash) View.VISIBLE else View.GONE
        btnFlash.isEnabled = !sibuk
        btnFlash.alpha = if (sibuk) 0.4f else 1f
        perbaruiTeksFlash()

        // Tombol Mode: hanya jika ada lebih dari satu mode yang bisa dipakai.
        btnMode.visibility =
            if (!kameraSiap || daftarMode().size < 2) View.GONE
            else View.VISIBLE
        btnMode.isEnabled = !sibuk
        btnMode.alpha = if (sibuk) 0.4f else 1f
        btnMode.text = when (mode) {
            MODE_VIDEO -> "Mode: Video"
            MODE_LIVE -> "Mode: Live"
            else -> "Mode: Foto"
        }

        // Tombol Durasi: hanya di mode Live.
        btnDurasi.visibility =
            if (modeLive && kameraSiap) View.VISIBLE else View.GONE
        btnDurasi.isEnabled = !sibuk
        btnDurasi.alpha = if (sibuk) 0.4f else 1f
        perbaruiTeksDurasi()

        // Tombol rana (tombol besar di tengah).
        when {
            modeVideo && sedangRekam -> {
                btnShutter.setBackgroundResource(R.drawable.bg_shutter_stop)
                btnShutter.contentDescription = "Hentikan rekaman"
            }
            modeVideo -> {
                btnShutter.setBackgroundResource(R.drawable.bg_shutter_video)
                btnShutter.contentDescription = "Mulai rekam"
            }
            modeLive -> {
                btnShutter.setBackgroundResource(R.drawable.bg_shutter_live)
                btnShutter.contentDescription = "Ambil Foto Live"
            }
            else -> {
                btnShutter.setBackgroundResource(R.drawable.bg_shutter)
                btnShutter.contentDescription = "Ambil foto"
            }
        }
        btnShutter.isEnabled = kameraSiap && !sedangLive
        btnShutter.alpha = if (sedangLive) 0.4f else 1f

        // Label kualitas video / waktu rekam.
        if (modeVideo || modeLive) {
            tvInfo.visibility = View.VISIBLE
            if (!sibuk) tvInfo.text = infoKualitas
        } else {
            tvInfo.visibility = View.GONE
        }
    }

    // ---------- Pesan di layar ----------

    private fun tampilkanPesan(teks: String, tetap: Boolean = false) {
        tvPesan.removeCallbacks(sembunyikanPesan)
        tvPesan.setOnClickListener(null)
        tvPesan.isClickable = false
        tvPesan.text = teks
        tvPesan.visibility = View.VISIBLE
        if (!tetap) tvPesan.postDelayed(sembunyikanPesan, 4000)
    }

    private fun bersihkanPesan() {
        tvPesan.removeCallbacks(sembunyikanPesan)
        tvPesan.visibility = View.GONE
    }

    private companion object {
        const val MODE_FOTO = 0
        const val MODE_VIDEO = 1
        const val MODE_LIVE = 2

        // Tahapan Foto Live
        const val FASE_DIAM = 0     // tidak sedang Foto Live
        const val FASE_BERSIAP = 1  // menyalakan lampu / memulai rekam
        const val FASE_REKAM = 2    // klip sedang direkam
        const val FASE_SIMPAN = 3   // memeriksa klip dan menyimpan foto

        // Batas atas durasi klip Live (detik). Dikunci 4 agar < 5 detik.
        const val DURASI_MAKS = 4

        // Jeda antara lampu menyala dan mulai merekam.
        const val JEDA_LAMPU_MS = 500L

        // Pengaman kalau kabar "rekaman mulai" tidak pernah datang.
        const val JEDA_PENGAMAN_MS = 3000L
    }
}
