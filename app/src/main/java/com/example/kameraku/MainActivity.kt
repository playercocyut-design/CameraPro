package com.example.kameraku

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var btnShutter: ImageButton
    private lateinit var btnFlash: TextView
    private lateinit var tvPesan: TextView

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var orientationListener: OrientationEventListener? = null

    private var modeFlash = ImageCapture.FLASH_MODE_OFF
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
        tvPesan = findViewById(R.id.tvPesan)

        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        btnShutter.isEnabled = false
        btnFlash.visibility = View.GONE
        perbaruiTeksFlash()

        btnShutter.setOnClickListener { ambilFoto() }
        btnFlash.setOnClickListener { gantiModeFlash() }

        // Agar foto tetap tegak walau HP diputar ke samping.
        orientationListener =
            object : OrientationEventListener(this@MainActivity) {
                override fun onOrientationChanged(orientation: Int) {
                    if (orientation ==
                        OrientationEventListener.ORIENTATION_UNKNOWN
                    ) return
                    imageCapture?.targetRotation = when (orientation) {
                        in 45..134 -> Surface.ROTATION_270
                        in 135..224 -> Surface.ROTATION_180
                        in 225..314 -> Surface.ROTATION_90
                        else -> Surface.ROTATION_0
                    }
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
    }

    override fun onResume() {
        super.onResume()
        cobaMulai()
    }

    // ---------- Izin ----------

    private fun daftarIzin(): Array<String> {
        val izin = mutableListOf(Manifest.permission.CAMERA)
        // Android 9 ke bawah butuh izin penyimpanan untuk menyimpan foto.
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            izin.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return izin.toTypedArray()
    }

    private fun semuaIzinAda(): Boolean = daftarIzin().all {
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
                peminta.launch(daftarIzin())
            } else {
                tampilkanIzinDitolak()
            }
            return
        }
        if (imageCapture != null || sedangMemulai) return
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

    private fun pasangKamera() {
        val provider = cameraProvider ?: return
        try {
            val pilihan = when {
                provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                    CameraSelector.DEFAULT_BACK_CAMERA
                provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                    CameraSelector.DEFAULT_FRONT_CAMERA
                else -> {
                    tampilkanPesan("HP ini tidak punya kamera yang bisa dipakai.")
                    return
                }
            }

            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)

            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            provider.unbindAll()
            val cam = provider.bindToLifecycle(this, pilihan, preview, capture)
            camera = cam
            imageCapture = capture

            // Tombol flash hanya muncul jika HP punya lampu flash.
            val adaFlash = cam.cameraInfo.hasFlashUnit()
            modeFlash = ImageCapture.FLASH_MODE_OFF
            capture.flashMode = modeFlash
            btnFlash.visibility = if (adaFlash) View.VISIBLE else View.GONE
            perbaruiTeksFlash()

            btnShutter.isEnabled = true
            bersihkanPesan()
        } catch (e: Exception) {
            imageCapture = null
            tampilkanPesan("Gagal membuka kamera: ${e.message ?: "tidak diketahui"}")
        }
    }

    // ---------- Flash ----------

    private fun gantiModeFlash() {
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
            ImageCapture.FLASH_MODE_AUTO -> "Flash: Otomatis"
            ImageCapture.FLASH_MODE_ON -> "Flash: Nyala"
            else -> "Flash: Mati"
        }
    }

    // ---------- Foto ----------

    private fun ambilFoto() {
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
