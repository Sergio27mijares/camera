package com.example.securitycamera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.firebase.firestore.FirebaseFirestore
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var viewFinder: PreviewView
    private lateinit var overlay: View
    private lateinit var tvStatus: TextView
    private lateinit var btnToggleAlarm: Button

    private var isArmed = false
    private var isAlarmTriggered = false

    private lateinit var cameraExecutor: ExecutorService
    private var ringtone: Ringtone? = null

    // Firebase
    private lateinit var db: FirebaseFirestore

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                startCamera()
            } else {
                Toast.makeText(this, "Permiso de cámara denegado", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewFinder = findViewById(R.id.viewFinder)
        overlay = findViewById(R.id.overlay)
        tvStatus = findViewById(R.id.tvStatus)
        btnToggleAlarm = findViewById(R.id.btnToggleAlarm)

        // Initialize Firebase
        db = FirebaseFirestore.getInstance()

        // Initialize Alarm Sound
        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ringtone = RingtoneManager.getRingtone(applicationContext, alarmUri)

        cameraExecutor = Executors.newSingleThreadExecutor()

        btnToggleAlarm.setOnClickListener {
            toggleSystem()
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun toggleSystem() {
        if (isArmed) {
            // Disarm
            isArmed = false
            isAlarmTriggered = false
            ringtone?.stop()
            tvStatus.text = "SISTEMA DESARMADO"
            tvStatus.setTextColor(Color.WHITE)
            btnToggleAlarm.text = "ARMAR SISTEMA"
            overlay.visibility = View.GONE
        } else {
            // Arm
            isArmed = true
            tvStatus.text = "SISTEMA ARMADO - DETECTANDO..."
            tvStatus.setTextColor(Color.GREEN)
            btnToggleAlarm.text = "DESARMAR"
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder()
                .build()
                .also {
                    it.setSurfaceProvider(viewFinder.surfaceProvider)
                }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor, MotionAnalyzer { hasMotion ->
                        if (isArmed && hasMotion && !isAlarmTriggered) {
                            triggerAlarm()
                        }
                    })
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, cameraSelector, preview, imageAnalyzer
                )
            } catch (exc: Exception) {
                Log.e("SecurityCamera", "Error al vincular casos de uso", exc)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    private fun triggerAlarm() {
        isAlarmTriggered = true
        Handler(Looper.getMainLooper()).post {
            tvStatus.text = "¡INTRUSO DETECTADO!"
            tvStatus.setTextColor(Color.RED)
            overlay.visibility = View.VISIBLE
            ringtone?.play()

            // Save to Firebase
            val log = hashMapOf(
                "event" to "Intrusion Detected",
                "timestamp" to System.currentTimeMillis()
            )
            db.collection("security_logs").add(log)
                .addOnSuccessListener {
                    Log.d("SecurityCamera", "Alarma guardada en Firebase")
                }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        ringtone?.stop()
    }
}

private class MotionAnalyzer(private val listener: (Boolean) -> Unit) : ImageAnalysis.Analyzer {

    private var lastLuma = 0.0

    private fun ByteBuffer.toByteArray(): ByteArray {
        rewind()
        val data = ByteArray(remaining())
        get(data)
        return data
    }

    override fun analyze(image: ImageProxy) {
        val buffer = image.planes[0].buffer
        val data = buffer.toByteArray()
        val pixels = data.map { it.toInt() and 0xFF }
        val luma = pixels.average()

        // Basic motion detection by comparing average luminance of frames
        if (lastLuma != 0.0) {
            val difference = abs(luma - lastLuma)
            // Threshold for motion (tweak this value for sensitivity)
            if (difference > 5.0) {
                listener(true)
            } else {
                listener(false)
            }
        }
        lastLuma = luma
        image.close()
    }
}
