package bg.gerdjika.jarvis.tools

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/** What a QR code or a barcode says, and what can be done with it. */
class Code(val text: String, private val stripes: Boolean = false) {
    enum class Kind { LINK, WIFI, GOODS, TEXT }

    private fun field(k: String) = Regex("(?:^WIFI:|;)$k:((?:\\\\.|[^;\\\\])*)").find(text)?.groupValues?.get(1)?.replace(Regex("\\\\(.)"), "$1").orEmpty()

    val kind = when {
        Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text) -> Kind.LINK
        text.startsWith("WIFI:", ignoreCase = true) && field("S").isNotEmpty() -> Kind.WIFI
        stripes && text.length in 8..14 && text.all { it.isDigit() } -> Kind.GOODS
        else -> Kind.TEXT
    }
    val network get() = field("S")
    val password get() = field("P")
    val open get() = field("T").let { it.equals("nopass", true) || it.isEmpty() && password.isEmpty() }
    /** The newest kind of lock, which the older one does not open. */
    val sae get() = field("T").equals("SAE", true)

    /** The part of an address that tells whose it is. */
    val site get() = Regex("^https?://([^/?#\\s]+)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.substringAfterLast('@')?.lowercase()?.removePrefix("www.").orEmpty()

    /** For the screen. */
    val label get() = when (kind) { Kind.LINK -> site; Kind.WIFI -> "Wi-Fi „$network“"; Kind.GOODS -> "Баркод $text"; Kind.TEXT -> text.replace('\n', ' ').take(48) }

    /** For the brain: everything but the password of a network, which is nobody's business. */
    val told get() = when (kind) {
        Kind.LINK -> "a QR code that leads to $text"
        Kind.WIFI -> "a QR code for the Wi-Fi network \"$network\"; camera_view with action=open_code connects the phone to it"
        Kind.GOODS -> "a barcode of goods, number $text; web_search finds what it is and what it costs"
        Kind.TEXT -> "a code that says: ${text.take(700)}"
    }
}

/** Finds such codes in the brightness of a picture, on the phone and without a network. */
class CodeReader {
    private val r = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE, BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.DATA_MATRIX))) }
    private var turn = false

    /**
     * [y]: one byte for every point, [stride] of them in a row. The sensor lies on its side, so the stripes of a barcode lie across for it, and only the
     * picture turned round shows them. A square code does not care. The two ways take turns, unless [both] are wanted at once.
     */
    fun read(y: ByteArray, stride: Int, w: Int, h: Int, both: Boolean): Code? {
        turn = !turn
        fun look(s: LuminanceSource) = runCatching { r.decodeWithState(BinaryBitmap(HybridBinarizer(s))) }.getOrNull().also { r.reset() }
        val got = (if (turn || both) look(PlanarYUVLuminanceSource(y, stride, h, 0, 0, w, h, false)) else null) ?: if (turn && !both) null else ByteArray(w * h).let { t ->
            for (j in 0 until h) for (i in 0 until w) t[i * h + h - 1 - j] = y[j * stride + i]
            look(PlanarYUVLuminanceSource(t, h, w, 0, 0, h, w, false))
        }
        val text = got?.text?.trim().orEmpty()
        return if (text.isEmpty()) null else Code(text, got!!.barcodeFormat != BarcodeFormat.QR_CODE && got.barcodeFormat != BarcodeFormat.DATA_MATRIX)
    }
}
