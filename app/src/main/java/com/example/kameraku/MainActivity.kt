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
    private var sedangLive = false
    private var durasiLive = 3
    private var flashLive = true
    private var namaLive = ""
    private var uriKlip: Uri? = null
    private var liveDihentikan = false
    private var klipSelesai = false
    private var klipOk = false
    private var fotoDiminta = false
    private var fotoStatus = FOTO_MENUNGGU

    private var sudahMintaIzin = false
    private var sedangMemulai = false

    private val handler = Handler(Looper.getMainLooper())

    private val sembunyikanPesan = Runnable {
        tvPesan.visibility = View.GONE
    }
    private val hentikanLiveRunnable = Runnable { akhiriRekamLive() }
    private val fotoLiveRunnable = Runnable { ambilFotoSaatRekam() }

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
        // Kalau aplikasi ditinggalkan saat merekam, hentikan rapi
        // agar file video tidak rusak.
        if (sedangRekam) {
            handler.removeCallbacks(hentikanLiveRunnable)
            handler.removeCallbacks(fotoLiveRunnable)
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

    // Mencoba 4K dulu. Kalau gagal, turun ke 1080p, 720p, lalu 480p.
    private fun pasangVideo(
        provider: ProcessCameraProvider,
        pilihan: CameraSelector
    ): Boolean {
        val rentangFps = pilihRentangFps(camera?.cameraInfo)
        val percobaanFps: List<Range<Int>?> =
            if (rentangFps != null) listOf(rentangFps, null) else listOf(null)

        for (q in kualitasDidukung) {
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

                    if (q != Quality.UHD) {
                        val sebab = if (kualitasDidukung.contains(Quality.UHD)) {
                            "4K gagal dibuka di HP ini"
                        } else {
                            "HP ini tidak mendukung video 4K"
                        }
                        tampilkanPesan("$sebab. Memakai ${namaKualitas(q)}.")
                    }
                    return true
                } catch (e: Exception) {
                    // Gagal: coba pilihan berikutnya.
                }
            }
        }
        return false
    }

    // ---------- Foto Live: pemasangan kamera ----------

    // Foto Live: Pratinjau + Video + Foto sekaligus. Kalau HP tidak bisa,
    // dipakai Pratinjau + Video saja (foto nanti diambil dari klip).
    // Kualitas klip: 1080p, lalu 720p, lalu 480p (4K tidak dipakai).
    private fun pasangLive(
        provider: ProcessCameraProvider,
        pilihan: CameraSelector
    ): Boolean {
        val daftar = kualitasDidukung.filter { it != Quality.UHD }

        for (q in daftar) {
            for (denganFoto in listOf(true, false)) {
                try {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(q))
                        .build()
                    val vc = VideoCapture.Builder(recorder).build()

                    val preview = Preview.Builder().build()
                    preview.setSurfaceProvider(previewView.surfaceProvider)

                    val foto: ImageCapture? = if (denganFoto) {
                        ImageCapture.Builder()
                            .setCaptureMode(
                                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                            )
                            .build()
                    } else {
                        null
                    }
                    foto?.flashMode = ImageCapture.FLASH_MODE_OFF

                    provider.unbindAll()
                    val cam = if (foto != null) {
                        provider.bindToLifecycle(this, pilihan, preview, vc, foto)
                    } else {
                        provider.bindToLifecycle(this, pilihan, preview, vc)
                    }
                    camera = cam
                    videoCapture = vc
                    imageCapture = foto
                    infoKualitas = "Live • " + namaKualitas(q)

                    val catatan = mutableListOf<String>()
                    if (q != Quality.FHD) {
                        catatan.add("Klip memakai ${namaKualitas(q)}.")
                    }
                    if (foto == null) {
                        catatan.add(
                            "Foto diambil dari klip " +
                                "(HP ini tidak bisa foto sambil merekam)."
                        )
                    }
                    if (catatan.isNotEmpty()) {
                        tampilkanPesan(catatan.joinToString(" "))
                    }
                    return true
                } catch (e: Exception) {
                    // Gagal: coba pilihan berikutnya.
                }
            }
        }
        return false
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

    private fun mulaiLive() {
        val vc = videoCapture
        if (vc == null) {
            tampilkanPesan("Kamera belum siap, tunggu sebentar.")
            return
        }

        val waktu = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date())
        namaLive = "LIVE_$waktu"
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

        // Siapkan keadaan sebelum merekam.
        liveDihentikan = false
        klipSelesai = false
        klipOk = false
        uriKlip = null
        fotoDiminta = false
        fotoStatus =
            if (imageCapture != null) FOTO_MENUNGGU else FOTO_PERLU_KLIP

        val (hasil, suaraAktif) = mulaiRekamanAman(vc, opsi) { e ->
            tanganiEventLive(e)
        }
        if (hasil == null) {
            tampilkanPesan("Gagal mulai merekam Foto Live.")
            return
        }

        rekaman = hasil
        sedangRekam = true
        sedangLive = true
        tvInfo.text = "● LIVE 0 / $durasiLive dtk"
        nyalakanTorchLive()
        perbaruiTampilan()

        if (!suaraAktif) {
            tampilkanPesan("Klip direkam tanpa suara (mikrofon tidak tersedia).")
        }
    }

    // Dipanggil CameraX setiap ada kabar dari rekaman Foto Live.
    private fun tanganiEventLive(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                // Rekaman benar-benar mulai: jadwalkan foto (di tengah klip)
                // dan penghentian rekaman (di akhir durasi).
                val ms = durasiMs()
                handler.postDelayed(hentikanLiveRunnable, ms)
                if (imageCapture != null) {
                    handler.postDelayed(fotoLiveRunnable, ms / 2)
                }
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
                handler.removeCallbacks(fotoLiveRunnable)
                matikanTorch()

                klipOk = !event.hasError()
                if (klipOk) uriKlip = event.outputResults.outputUri
                klipSelesai = true

                // Foto belum sempat diminta: nanti diambil dari klip.
                if (!fotoDiminta && fotoStatus == FOTO_MENUNGGU) {
                    fotoStatus = FOTO_PERLU_KLIP
                }
                selesaikanLive()
            }
            else -> {}
        }
    }

    // Waktu klip habis: hentikan rekaman, matikan lampu.
    private fun akhiriRekamLive() {
        liveDihentikan = true
        handler.removeCallbacks(hentikanLiveRunnable)
        rekaman?.stop()
        matikanTorch()
        tvInfo.text = "Menyimpan…"
    }

    // Jalur utama: ambil foto beresolusi penuh saat klip masih direkam.
    private fun ambilFotoSaatRekam() {
        val capture = imageCapture
        if (capture == null || !sedangRekam) {
            if (fotoStatus == FOTO_MENUNGGU) fotoStatus = FOTO_PERLU_KLIP
            return
        }
        fotoDiminta = true

        val nilai = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$namaLive.jpg")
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

        try {
            capture.takePicture(
                opsi,
                ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(
                        hasil: ImageCapture.OutputFileResults
                    ) {
                        fotoStatus = FOTO_BERHASIL
                        selesaikanLive()
                    }

                    override fun onError(exc: ImageCaptureException) {
                        // Foto gagal: nanti diambil dari klip.
                        fotoStatus = FOTO_PERLU_KLIP
                        selesaikanLive()
                    }
                }
            )
        } catch (e: Exception) {
            fotoStatus = FOTO_PERLU_KLIP
        }
    }

    // Dipanggil setiap ada kabar (klip selesai / foto selesai).
    // Baru bertindak kalau keduanya sudah jelas hasilnya.
    private fun selesaikanLive() {
        if (!sedangLive || !klipSelesai) return
        if (fotoStatus == FOTO_MENUNGGU) return

        if (fotoStatus == FOTO_PERLU_KLIP && klipOk) {
            simpanFotoDariKlip()
            return
        }

        val fotoOk = fotoStatus == FOTO_BERHASIL
        val pesan = when {
            klipOk && fotoOk -> "Foto Live tersimpan: 1 klip + 1 foto di galeri."
            fotoOk -> "Klip video gagal, hanya foto yang tersimpan."
            else -> "Foto Live gagal disimpan."
        }
        akhiriLive(pesan)
    }

    // Jalur cadangan: ambil satu bingkai dari klip yang sudah jadi.
    private fun simpanFotoDariKlip() {
        val uri = uriKlip
        if (uri == null) {
            akhiriLive("Klip tersimpan, tetapi foto gagal dibuat.")
            return
        }
        tvInfo.text = "Menyimpan foto…"
        Thread {
            val berhasil = try {
                ambilBingkaiDanSimpan(uri)
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                akhiriLive(
                    if (berhasil) {
                        "Foto Live tersimpan: klip + foto " +
                            "(foto diambil dari klip)."
                    } else {
                        "Klip tersimpan, tetapi foto gagal dibuat."
                    }
                )
            }
        }.start()
    }

    private fun ambilBingkai(
        pengambil: MediaMetadataRetriever,
        waktuUs: Long,
        opsi: Int
    ): Bitmap? = try {
        pengambil.getFrameAtTime(waktuUs, opsi)
    } catch (e: Exception) {
        null
    }

    // Dijalankan di thread terpisah (bukan thread layar).
    private fun ambilBingkaiDanSimpan(uri: Uri): Boolean {
        val pengambil = MediaMetadataRetriever()
        val bitmap: Bitmap? = try {
            pengambil.setDataSource(this, uri)
            val durasiMsKlip = pengambil
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val tengahUs = durasiMsKlip * 1000L / 2
            ambilBingkai(
                pengambil, tengahUs, MediaMetadataRetriever.OPTION_CLOSEST
            ) ?: ambilBingkai(
                pengambil, tengahUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: ambilBingkai(
                pengambil, 0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            )
        } finally {
            try {
                pengambil.release()
            } catch (e: Exception) {
                // diabaikan
            }
        }
        if (bitmap == null) return false

        val nilai = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$namaLive.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/KameraKu")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uriFoto = contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, nilai
        ) ?: return false

        var tersimpan = false
        try {
            contentResolver.openOutputStream(uriFoto)?.use { keluaran ->
                tersimpan = bitmap.compress(
                    Bitmap.CompressFormat.JPEG, 95, keluaran
                )
            }
        } catch (e: Exception) {
            tersimpan = false
        }

        if (!tersimpan) {
            try {
                contentResolver.delete(uriFoto, null, null)
            } catch (e: Exception) {
                // diabaikan
            }
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val selesai = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            contentResolver.update(uriFoto, selesai, null, null)
        }
        return true
    }

    // Semua selesai: kembalikan layar ke keadaan siap.
    private fun akhiriLive(pesan: String) {
        handler.removeCallbacks(hentikanLiveRunnable)
        handler.removeCallbacks(fotoLiveRunnable)
        sedangLive = false
        sedangRekam = false
        rekaman = null
        matikanTorch()
        tampilkanPesan(pesan)
        perbaruiTampilan()
    }

    private fun nyalakanTorchLive() {
        if (!flashLive) return
        try {
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                camera?.cameraControl?.enableTorch(true)
            }
        } catch (e: Exception) {
            // Lampu tidak bisa dinyalakan: klip tetap direkam.
        }
    }

    private fun matikanTorch() {
        try {
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                camera?.cameraControl?.enableTorch(false)
            }
        } catch (e: Exception) {
            // diabaikan
        }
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

    private fun gantiModeFlash() {
        if (modeVideo || sedangLive) return
        if (camera?.cameraInfo?.hasFlashUnit() != true) return

        // Mode Live: tombol ini hanya menyala/mematikan lampu (torch).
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
        val adaFlash = !modeVideo && camera?.cameraInfo?.hasFlashUnit() == true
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

        const val FOTO_MENUNGGU = 0
        const val FOTO_BERHASIL = 1
        const val FOTO_PERLU_KLIP = 2

        // Batas atas durasi klip Live (detik). Dikunci 4 agar < 5 detik.
        const val DURASI_MAKS = 4
    }
}
