package com.example.kameraku

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
    private var modeVideo = false
    private var sedangRekam = false
    private var kualitasDidukung: List<Quality> = emptyList()
    private var infoKualitas = ""

    private var sudahMintaIzin = false
    private var sedangMemulai = false

    private val sembunyikanPesan = Runnable {
        tvPesan.visibility = View.GONE
    }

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
        tvInfo = findViewById(R.id.tvInfo)
        tvPesan = findViewById(R.id.tvPesan)

        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        btnShutter.isEnabled = false
        btnFlash.visibility = View.GONE
        btnMode.visibility = View.GONE
        tvInfo.visibility = View.GONE
        perbaruiTeksFlash()

        btnShutter.setOnClickListener { tekanShutter() }
        btnFlash.setOnClickListener { gantiModeFlash() }
        btnMode.setOnClickListener { gantiMode() }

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
        if (sedangRekam) rekaman?.stop()
    }

    override fun onResume() {
        super.onResume()
        cobaMulai()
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

    // Memasang kamera sesuai mode (foto atau video).
    private fun pasangKamera() {
        val provider = cameraProvider ?: return
        try {
            val pilihan = selektor ?: pilihKamera(provider) ?: return
            selektor = pilihan
            bersihkanPesan()

            if (modeVideo) {
                if (!pasangVideo(provider, pilihan)) {
                    modeVideo = false
                    val fotoBerhasil = pasangFoto(provider, pilihan)
                    if (fotoBerhasil) {
                        tampilkanPesan(
                            "Mode video gagal dibuka. Kembali ke mode foto."
                        )
                    }
                }
            } else {
                pasangFoto(provider, pilihan)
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

    private fun gantiMode() {
        if (sedangRekam) return
        if (!modeVideo && kualitasDidukung.isEmpty()) {
            tampilkanPesan("HP ini tidak mendukung rekam video.")
            return
        }
        modeVideo = !modeVideo
        pasangKamera()
    }

    private fun tekanShutter() {
        if (modeVideo) {
            if (sedangRekam) hentikanRekam() else mulaiRekam()
        } else {
            ambilFoto()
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

        var suaraAktif = adaMikrofon() && izinMicDiberikan()
        var hasil: Recording? = null
        try {
            hasil = buatRekaman(vc, opsi, suaraAktif)
        } catch (e: Exception) {
            if (suaraAktif) {
                // Coba lagi tanpa suara.
                suaraAktif = false
                try {
                    hasil = buatRekaman(vc, opsi, false)
                } catch (e2: Exception) {
                    // dibiarkan, ditangani di bawah
                }
            }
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

    @SuppressLint("MissingPermission")
    private fun buatRekaman(
        vc: VideoCapture<Recorder>,
        opsi: MediaStoreOutputOptions,
        pakaiSuara: Boolean
    ): Recording {
        var tunda = vc.output.prepareRecording(this, opsi)
        if (pakaiSuara) tunda = tunda.withAudioEnabled()
        return tunda.start(ContextCompat.getMainExecutor(this)) { event ->
            tanganiEvent(event)
        }
    }

    private fun hentikanRekam() {
        btnShutter.isEnabled = false
        rekaman?.stop()
    }

    // Dipanggil CameraX setiap ada kabar dari rekaman.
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

    // ---------- Flash ----------

    private fun gantiModeFlash() {
        if (modeVideo) return
        if (camera?.cameraInfo?.hasFlashUnit() != true) return
        modeFlash = when (modeFlash) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = modeFlash
        perbaruiTeksFlash()
    }

    private fun perbaruiTeksFlash() {
        btnFlash.text = when (modeFlash) {
            ImageCapture.FLASH_MODE_AUTO -> "Flash: Auto"
            ImageCapture.FLASH_MODE_ON -> "Flash: Nyala"
            else -> "Flash: Mati"
        }
    }

    // ---------- Foto ----------

    private fun ambilFoto() {
        if (modeVideo) return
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

        // Flash: hanya di mode foto dan hanya jika HP punya lampu flash.
        val adaFlash = !modeVideo && camera?.cameraInfo?.hasFlashUnit() == true
        btnFlash.visibility = if (adaFlash) View.VISIBLE else View.GONE
        perbaruiTeksFlash()

        // Tombol Mode: hanya jika HP bisa merekam video.
        btnMode.visibility =
            if (kualitasDidukung.isEmpty() || !kameraSiap) View.GONE
            else View.VISIBLE
        btnMode.isEnabled = !sedangRekam
        btnMode.alpha = if (sedangRekam) 0.4f else 1f
        btnMode.text = if (modeVideo) "Mode: Video" else "Mode: Foto"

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
            else -> {
                btnShutter.setBackgroundResource(R.drawable.bg_shutter)
                btnShutter.contentDescription = "Ambil foto"
            }
        }
        btnShutter.isEnabled = kameraSiap

        // Label kualitas video / waktu rekam.
        if (modeVideo) {
            tvInfo.visibility = View.VISIBLE
            if (!sedangRekam) tvInfo.text = infoKualitas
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
}
