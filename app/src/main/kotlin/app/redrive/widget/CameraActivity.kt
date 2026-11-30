package app.redrive.widget

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import app.redrive.sync.CameraQueue
import java.io.File

/**
 * Invisible activity behind the widget: opens the phone's camera, drops each shot into the
 * Konula Camera queue, and reopens the camera so you can keep shooting. Back in the camera ends it.
 */
class CameraActivity : ComponentActivity() {
    private var pending: File? = null
    private var video = false

    private val photo = registerForActivityResult(ActivityResultContracts.TakePicture()) { done(it) }
    private val clip = registerForActivityResult(ActivityResultContracts.CaptureVideo()) { done(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        video = intent.getStringExtra(EXTRA_MODE) == MODE_VIDEO
        pending = savedInstanceState?.getString("pending")?.let(::File)
        if (savedInstanceState == null) shoot()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pending?.let { outState.putString("pending", it.path) }
    }

    private fun shoot() {
        val f = CameraQueue.newFile(this, video)
        pending = f
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        try {
            if (video) clip.launch(uri) else photo.launch(uri)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No camera app found", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun done(ok: Boolean) {
        val f = pending
        pending = null
        if (ok && f != null && f.length() > 0) {
            CameraQueue.enqueue(this)
            ReCameraWidget.update(this)
            Toast.makeText(this, "Saved to Konula", Toast.LENGTH_SHORT).show()
            shoot()
        } else {
            f?.delete()
            finish()
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_PHOTO = "photo"
        const val MODE_VIDEO = "video"
    }
}
