package bg.gerdjika.jarvis.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import bg.gerdjika.jarvis.service.JarvisService
import bg.gerdjika.jarvis.tools.Handed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** "Share → Jarvis" from any app, and "Jarvis" in the menu that appears over selected text. Has no face of its own. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val i = intent
        val text = (i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT) ?: i.getCharSequenceExtra(Intent.EXTRA_TEXT))?.toString().orEmpty().trim()
        val pic = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
        lifecycleScope.launch {
            // the right to read the picture ends together with this page, so it is read here
            val jpg = pic?.let { withContext(Dispatchers.IO) { load(it) } }
            if (text.isEmpty() && jpg == null) Toast.makeText(this@ShareActivity, "Това не мога да го отворя", Toast.LENGTH_LONG).show()
            else {
                Handed.now = Handed(i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim(), text, jpg)
                if (!JarvisService.start(this@ShareActivity, JarvisService.HANDED)) startActivity(Intent(this@ShareActivity, MainActivity::class.java))
            }
            finish()
        }
    }

    private fun load(u: Uri): ByteArray? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        val k = maxOf(o.outWidth, o.outHeight) / 1500
        val b = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = maxOf(1, Integer.highestOneBit(maxOf(1, k))) }) } ?: return null
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }.getOrNull()
}
