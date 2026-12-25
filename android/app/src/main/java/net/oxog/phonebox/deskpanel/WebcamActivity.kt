@file:Suppress("DEPRECATION") // android.hardware.Camera: enough for this first test, works from Android 5

package net.oxog.phonebox.deskpanel

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Webcam test: while this screen is open, serves the camera as MJPEG on the tablet's 127.0.0.1:8770.
 * The computer reaches it with "adb forward tcp:8770 tcp:8770" and opens http://127.0.0.1:8770.
 */
class WebcamActivity : Activity(), SurfaceHolder.Callback {
    private var camera: Camera? = null
    private var server: ServerSocket? = null
    private lateinit var view: SurfaceView
    private val frameLock = Object()
    private var frame: ByteArray? = null
    private var frameNumber = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = SurfaceView(this)
        setContentView(view)
        view.holder.addCallback(this)
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) start() else finish()
    }

    override fun surfaceCreated(holder: SurfaceHolder) = start()
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) = stop()

    private fun start() {
        if (camera != null || !view.holder.surface.isValid) return
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val cam = Camera.open(0) ?: return
            camera = cam
            val params = cam.parameters
            val size = params.supportedPreviewSizes.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) }!!
            params.setPreviewSize(size.width, size.height)
            params.previewFormat = ImageFormat.NV21
            cam.parameters = params
            cam.setPreviewDisplay(view.holder)
            cam.setPreviewCallback { data, _ ->
                val out = ByteArrayOutputStream()
                YuvImage(data, ImageFormat.NV21, size.width, size.height, null)
                    .compressToJpeg(Rect(0, 0, size.width, size.height), 70, out)
                synchronized(frameLock) {
                    frame = out.toByteArray()
                    frameNumber++
                    frameLock.notifyAll()
                }
            }
            cam.startPreview()
            serve()
        } catch (e: Exception) {
            Toast.makeText(this, "Fotocamera: ${e.message}", Toast.LENGTH_LONG).show()
            stop()
        }
    }

    private fun serve() {
        val socket = ServerSocket(8770, 4, InetAddress.getByName("127.0.0.1"))
        server = socket
        thread {
            try {
                while (true) {
                    val client = socket.accept()
                    thread { stream(client) }
                }
            } catch (_: Exception) {
                // the screen was closed
            }
        }
    }

    private fun stream(client: Socket) {
        try {
            client.use {
                it.getInputStream().read(ByteArray(4096))
                val out = it.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nCache-Control: no-store\r\nContent-Type: multipart/x-mixed-replace; boundary=f\r\n\r\n".toByteArray())
                var sent = 0L
                while (server != null) {
                    val jpeg = synchronized(frameLock) {
                        if (frameNumber == sent) frameLock.wait(1000)
                        if (frameNumber == sent) null else frame.also { sent = frameNumber }
                    } ?: continue
                    out.write("--f\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray())
                    out.write(jpeg)
                    out.write("\r\n".toByteArray())
                    out.flush()
                }
            }
        } catch (_: Exception) {
            // the browser closed the page
        }
    }

    private fun stop() {
        server?.close()
        server = null
        camera?.apply {
            setPreviewCallback(null)
            stopPreview()
            release()
        }
        camera = null
    }
}
