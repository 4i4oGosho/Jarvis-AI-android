package bg.gerdjika.jarvis.tools

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.MediaStore
import bg.gerdjika.jarvis.brain.Gemini
import bg.gerdjika.jarvis.core.Bus
import bg.gerdjika.jarvis.core.Card
import bg.gerdjika.jarvis.core.Words
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Mail, pictures from the gallery, contacts, codes: small jobs that otherwise take a dozen taps. */
object Handy {
    private val ctx get() = Kit.ctx

    // ------------------------------------------------------------------ pictures

    private val seePictures = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    private fun maySee() = Kit.may(seePictures) || Build.VERSION.SDK_INT >= 34 && ctx.checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == PackageManager.PERMISSION_GRANTED

    private fun latest(which: String, n: Int): List<Uri> {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val where = when (which) {
            "screenshot" -> MediaStore.Images.Media.RELATIVE_PATH + " LIKE '%creenshot%'"
            "photo" -> MediaStore.Images.Media.RELATIVE_PATH + " LIKE 'DCIM/%' AND " + MediaStore.Images.Media.RELATIVE_PATH + " NOT LIKE '%creenshot%'"
            else -> null
        }
        val out = ArrayList<Uri>()
        ctx.contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID), where, null, MediaStore.Images.Media.DATE_ADDED + " DESC")?.use { c ->
            while (c.moveToNext() && out.size < n) out += ContentUris.withAppendedId(base, c.getLong(0))
        }
        return out
    }

    private suspend fun load(u: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
            val k = maxOf(o.outWidth, o.outHeight) / 1400
            ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = maxOf(1, Integer.highestOneBit(maxOf(1, k))) }) }
        }.getOrNull()
    }

    suspend fun pictures(action: String, which: String, question: String, to: String, app: String, count: Int): Out {
        if (!maySee()) return fail("No access to the pictures. Tell the owner to allow Pictures in the Jarvis setup screen.")
        val l = latest(which, count.coerceIn(1, 10))
        if (l.isEmpty()) return fail("There is no such picture in the gallery.")
        return when (action) {
            "look" -> {
                val b = load(l.first()) ?: return fail("The picture could not be opened.")
                Bus.card.value = Card.Picture(b, if (which == "screenshot") "Последната снимка на екрана" else "Последната снимка")
                val jpg = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 84, it) }.toByteArray()
                ok(
                    "In the picture: " + Gemini.quick(
                        "This is the latest ${if (which == "screenshot") "screenshot" else "photo"} from the owner's phone; he shoots video and photographs for a living. ${question.ifEmpty { "Describe what matters in it." }} " +
                            "Answer in at most five sentences. If he asks for an opinion on the photograph, be specific about light, framing, focus and colour, and honest. Do not identify real people by their face. Never repeat passwords, card numbers or codes.", jpg
                    )
                )
            }
            "open" -> if (Apps.start(Intent(Intent.ACTION_VIEW, l.first()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))) ok("Opened.", "Here it is, sir.") else fail("No gallery app opened it.")
            else -> share(l, to, app)
        }
    }

    private val shareTargets = mapOf(
        "whatsapp" to "com.whatsapp", "viber" to "com.viber.voip", "telegram" to "org.telegram.messenger", "messenger" to "com.facebook.orca", "instagram" to "com.instagram.android", "gmail" to "com.google.android.gm",
        "drive" to "com.google.android.apps.docs", "capcut" to "com.lemon.lvoverseas", "discord" to "com.discord"
    )

    /** WhatsApp takes the picture straight to one person; the others open their own list of people. */
    private suspend fun share(l: List<Uri>, to: String, app: String): Out {
        val pkg = shareTargets[app]
        if (app.isNotEmpty() && pkg != null && !Apps.has(pkg)) return fail("$app is not installed.")
        val i = if (l.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, l[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(l))
        i.setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (pkg != null) i.setPackage(pkg)
        val what = if (l.size == 1) "the picture" else "${l.size} pictures"
        if (app == "whatsapp" && to.isNotEmpty()) {
            if (!Kit.may(Manifest.permission.READ_CONTACTS)) return Kit.lacks(Manifest.permission.READ_CONTACTS)
            return People.meant(to, 0, "На кого да изпратя снимката?") { p ->
                val t = p.firstOrNull { it.primary } ?: p.first()
                i.putExtra("jid", People.e164(t.number) + "@s.whatsapp.net")
                Kit.askFirst("Send $what to ${t.name} on WhatsApp, sir?", "${if (l.size == 1) "Последната снимка" else "Последните ${l.size} снимки"} до ${t.name} в WhatsApp", no = { People.forget(to) }, said = "On its way, sir.") {
                    Lock.need()
                    if (!Apps.start(i)) throw Snag("WhatsApp did not open, sir. Nothing has been sent.")
                    Chats.press("WhatsApp", listOf("com.whatsapp"), null)
                    "Sent to ${t.name}."
                }
            }
        }
        val opened = Apps.start(if (pkg != null) i else Intent.createChooser(i, "Сподели"))
        if (!opened) return fail("Sharing did not open.")
        return if (to.isEmpty()) ok("The share screen is open with $what.", "Choose where, sir.") else arrive("$what is attached in $app. Now find \"$to\" in the list on the screen and choose that person; sending needs his yes.", pkg)
    }

    // ------------------------------------------------------------------ mail

    private fun mailOf(who: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Email.ADDRESS), null, null, null
        )?.use { c -> while (c.moveToNext()) out += (c.getString(0) ?: continue) to (c.getString(1) ?: continue) }
        return Words.best(who, out.distinct(), .78) { listOf(it.first) }.map { it.first }
    }

    fun email(to: String, subject: String, body: String): Out {
        if (body.isBlank()) return fail("What should the mail say? Ask him, or write a draft and read it to him.")
        val direct = Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+").find(to.replace(" ", ""))?.value
        val (name, mail) = if (direct != null) direct to direct else {
            if (to.isBlank()) return fail("To whom? Ask him.")
            if (!Kit.may(Manifest.permission.READ_CONTACTS)) return Kit.lacks(Manifest.permission.READ_CONTACTS)
            val l = mailOf(to)
            when {
                l.isEmpty() -> return fail("There is no e-mail address for \"$to\" in the contacts. Ask for the address.")
                l.map { it.second }.distinct().size > 1 -> return ok("Several addresses match: ${l.joinToString { "${it.first} ${it.second}" }}. Ask which one.")
                else -> l.first()
            }
        }
        return Kit.askFirst("The mail to $name, about ${if (subject.isEmpty()) "nothing in particular" else "„$subject“"}, is written. Shall I send it, sir?", "Имейл до $mail\n„$subject“\n${body.take(500)}", said = "The mail is on its way, sir.") {
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_EMAIL, arrayOf(mail)).putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)
            if (Apps.has("com.google.android.gm")) i.setPackage("com.google.android.gm")
            Lock.need()
            if (!Apps.start(i)) throw Snag("There is no mail app on this phone, sir.")
            Chats.press(if (i.`package` != null) "Gmail" else "the mail app", listOfNotNull(i.`package`), null)
            "Sent to $mail."
        }
    }

    // ------------------------------------------------------------------ people

    fun contact(action: String, name: String, number: String, email: String): Out {
        if (action == "add") {
            val i = Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).putExtra(ContactsContract.Intents.Insert.NAME, name)
            if (number.isNotEmpty()) i.putExtra(ContactsContract.Intents.Insert.PHONE, number)
            if (email.isNotEmpty()) i.putExtra(ContactsContract.Intents.Insert.EMAIL, email)
            return if (Apps.start(i)) ok("The contact form is open and filled in; the owner has to tap save.", "Filled in, sir. Tap save if it looks right.") else fail("The contacts app did not open.")
        }
        if (!Kit.may(Manifest.permission.READ_CONTACTS)) return Kit.lacks(Manifest.permission.READ_CONTACTS)
        val p = People.find(name)
        val m = runCatching { mailOf(name) }.getOrDefault(emptyList()).take(3)
        if (p.isEmpty() && m.isEmpty()) return fail("No contact resembling \"$name\".")
        Bus.card.value = Card.Rows("Контакти", p.take(4).map { Card.Row("", it.name, it.number) } + m.map { Card.Row("", it.first, it.second) })
        return ok(p.joinToString("\n") { "${it.name}: ${it.number}" } + m.joinToString("") { "\n${it.first}: ${it.second}" } + "\nThe number is shown on the screen. Read it out in groups only if he asks to hear it.")
    }

    // ------------------------------------------------------------------ codes

    fun qr(text: String, title: String): Out {
        if (text.isBlank()) return fail("What should the code contain?")
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        val k = maxOf(1, 720 / m.width)
        val px = IntArray(m.width * k * m.height * k)
        for (y in 0 until m.height * k) for (x in 0 until m.width * k) px[y * m.width * k + x] = if (m.get(x / k, y / k)) 0xFF03060B.toInt() else 0xFFFFFFFF.toInt()
        Bus.card.value = Card.Picture(Bitmap.createBitmap(px, m.width * k, m.height * k, Bitmap.Config.ARGB_8888), title.ifEmpty { text.take(60) }, keep = true)
        return ok("The QR code is on the screen.", "Here is the code, sir.")
    }

    suspend fun camera(mode: String): Out {
        // on a locked phone the camera has a door of its own: it takes pictures, but does not show the ones that are there already
        val over = Lock.firm && mode != "video"
        if (!over) Lock.need()
        val i = Intent(if (over) MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE else if (mode == "video") MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        if (mode == "selfie") i.putExtra("android.intent.extras.CAMERA_FACING", 1).putExtra("android.intent.extras.LENS_FACING_FRONT", 1).putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
        return if (if (over) Apps.over(i) else Apps.start(i)) Out(true, "The camera app is open${if (mode == "video") " for video" else ""}.", "Ready when you are, sir.", end = true) else fail("The camera did not open.")
    }
}

val handyTools = listOf(
    Tool(
        "photos", "The latest pictures in his gallery: look at one and say something about it, open it, or share it.",
        schema(
            str("action", "What", true, listOf("look", "open", "share")), str("which", "Which pictures, default any", false, listOf("photo", "screenshot", "any")), str("question", "look: what he wants to know"),
            int("count", "share: how many of the latest, default 1"), str("to", "share: the person"), str("app", "share: with which app", false, listOf("whatsapp", "viber", "telegram", "messenger", "instagram", "gmail", "drive", "capcut", "discord"))
        )
    ) { a -> Handy.pictures(a.s("action"), a.s("which"), a.s("question"), a.s("to"), a.s("app"), a.i("count", 1)) },
    Tool(
        "send_email", "Write and send an e-mail. Write the whole text yourself, in the language he wants, polite and complete, signed with his name. Asks the owner first.",
        schema(str("to", "Address, or a contact's name", true), str("subject", "Subject", true), str("body", "The whole text", true))
    ) { a -> Handy.email(a.s("to"), a.s("subject"), a.s("body")) },
    Tool(
        "contact", "Look up somebody's number or e-mail, or add a new contact.",
        schema(str("action", "What", true, listOf("find", "add")), str("name", "Name", true), str("number", "add: number"), str("email", "add: e-mail"))
    ) { a -> Handy.contact(a.s("action"), a.s("name"), a.s("number"), a.s("email")) },
    Tool("calculate", "Exact arithmetic. Use it for every sum that is more than trivial.", schema(str("expression", "With + - * / ^ % ( ) sqrt sin cos tan ln log round min max avg; 20% of 150 is 150*20%", true), str("label", "What it is, short, in Bulgarian, with the unit"))) { a ->
        runCatching { Sums.text(Sums.of(a.s("expression"))) }.fold({
            Bus.card.value = Card.Figure(a.s("label").ifEmpty { "Сметката" }, it, a.s("expression").take(80))
            ok("${a.s("expression")} = $it")
        }, { fail("That cannot be calculated: ${it.message}") })
    },
    Tool("show_qr", "Show a QR code on the screen for others to scan: a link, a profile, a wifi, a contact.", schema(str("text", "What the code holds, e.g. https://instagram.com/name", true), str("title", "Caption, short"))) { a -> Handy.qr(a.s("text"), a.s("title")) },
    Tool("open_camera", "Open the camera app so that he can shoot himself.", schema(str("mode", "Mode", true, listOf("photo", "video", "selfie")))) { a -> Handy.camera(a.s("mode")) },
)
