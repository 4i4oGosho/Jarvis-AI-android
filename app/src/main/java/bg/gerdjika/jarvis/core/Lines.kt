package bg.gerdjika.jarvis.core

/**
 * Everything he says without thinking about it, in his second language. The English of the code is the key: a tool says "Done, sir.", and when he is
 * to speak Bulgarian, what is heard is what stands next to it here. {a} is taken over as it is, {a*} has a line of its own in this list.
 * It is not a dictionary but a second butler: where a joke does not survive the crossing, there is another one.
 * LogicTest goes through the whole code and complains about every ready line that has no counterpart here.
 */
object Lines {
    val bulgarian get() = Prefs.replyLanguage == "bg"

    /** The line in the language he is to be spoken to in. One that nobody has translated stays as it is; the English voice will say it. */
    fun his(s: String): String = if (bulgarian) bg(s) ?: s else s

    /** The line when it is there for him to hear, or null when only the model can find the words. */
    fun ready(s: String?): String? = if (s.isNullOrBlank() || !bulgarian) s else bg(s)

    /** One of two, for the few places where a sentence is put together from figures and names. */
    fun either(en: String, bg: String) = if (bulgarian) bg else en

    /** Only a name: "Phonk, sir." */
    fun named(n: String) = "$n, ${if (bulgarian) "сър" else "sir"}."

    fun cyrillic(s: String) = s.any { it in 'а'..'я' || it in 'А'..'Я' }

    /** The Bulgarian for a ready line, or null when there is none. What is Bulgarian already is taken as it is. */
    fun bg(s: String): String? {
        val t = s.trim()
        if (t.isEmpty()) return s
        if (done(t)) return t
        whole(t)?.let { return it }
        val parts = t.split(stops)
        return if (parts.size in 2..8) row(parts, 0) else null
    }

    /** Several ready lines, one after the other; some of them have more than one sentence. */
    private fun row(parts: List<String>, from: Int): String? {
        for (to in parts.size downTo from + 1) {
            if (from == 0 && to == parts.size) continue                       // that has been tried
            val a = whole(parts.subList(from, to).joinToString(" ")) ?: continue
            if (to == parts.size) return a
            row(parts, to)?.let { return "$a $it" }
        }
        return null
    }

    /** A whole sentence in English in the middle of his Bulgarian: something nobody has translated, or that he is reading out. */
    fun foreign(s: String) = !cyrillic(s) && little.findAll(s).count() * 5 >= s.split(' ').size && s.split(' ').size > 2

    private val little = Regex("(?<![\\p{L}])(sir|the|is|it|you|your|I|shall|and|to|of|at|in|on|by|my|not|has|have)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val his = Regex("(?<![\\p{L}])[Сс]ър(?![\\p{L}])")
    /** Bulgarian already, whatever English names there may be in it. */
    private fun done(t: String) = his.containsMatchIn(t) || t.firstOrNull { it.isLetter() }?.let { cyrillic("$it") } == true && !little.containsMatchIn(t)

    private val stops = Regex("(?<=[.!?])\\s+(?=[\\p{Lu}\\d„])")

    private class Form(val from: Regex, val names: List<String>, val to: String, val head: String, val tail: String, val weight: Int)

    private val slot = Regex("\\{(\\w+)(\\*?)\\}")
    private val table: Pair<Map<String, String>, List<Form>> by lazy {
        val exact = HashMap<String, String>()
        val forms = ArrayList<Form>()
        for (l in listOf(MANNERS, PHONE, SOUND, HOUSE, MORNING).flatMap { it.lines() }) {
            val at = l.indexOf(" = ")
            if (at < 0) continue
            val en = l.substring(0, at).trim()
            val bg = l.substring(at + 3).trim()
            val slots = slot.findAll(en).toList()
            if (slots.isEmpty()) { exact[en] = bg; continue }
            val b = StringBuilder("^")
            var p = 0
            for (m in slots) { b.append(Regex.escape(en.substring(p, m.range.first))).append("(.+?)"); p = m.range.last + 1 }
            b.append(Regex.escape(en.substring(p))).append("$")
            forms += Form(Regex(b.toString(), RegexOption.DOT_MATCHES_ALL), slots.map { it.groupValues[1] }, bg, en.substring(0, slots[0].range.first), en.substring(p), en.length - slots.sumOf { it.value.length })
        }
        exact to forms.sortedByDescending { it.weight }
    }

    private fun whole(s: String): String? {
        val (exact, forms) = table
        exact[s]?.let { return it }
        for (f in forms) {
            if (s.length < f.weight || !s.startsWith(f.head) || !s.endsWith(f.tail)) continue
            val m = f.from.find(s) ?: continue
            var all = true
            val out = slot.replace(f.to) { x ->
                val v = m.groupValues[1 + f.names.indexOf(x.groupValues[1])]
                if (x.groupValues[2].isEmpty()) v else bg(v) ?: v.also { all = false }
            }
            if (all) return counted(out)
        }
        return null
    }

    private val single = listOf("минути" to "минута", "часа" to "час", "дни" to "ден", "процента" to "процент", "пъти" to "път", "неща" to "нещо", "снимки" to "снимка", "плейлиста" to "плейлист", "секунди" to "секунда")

    /** One minute, two minutes. */
    internal fun counted(s: String): String {
        var t = s
        for ((many, one) in single) t = t.replace(Regex("(?<![\\d.,:])1 $many(?![\\p{L}])"), "1 $one")
        // "във Варна", "в Равда", "със Слави", "с Рени"
        t = within.replace(t) { m -> m.groupValues[1] + (if (m.groupValues[3].lowercase() in "вфvf") "във " else "в ") + m.groupValues[2] + m.groupValues[3] }
        t = along.replace(t) { m -> m.groupValues[1] + (if (m.groupValues[3].lowercase() in "сзsz") "със " else "с ") + m.groupValues[2] + m.groupValues[3] }
        return t.replace("Остават 1 ", "Остава 1 ")
    }
    private val within = Regex("(^|[^\\p{L}])в(?:ъв)? ([„\"]?)(\\p{L})")
    private val along = Regex("(^|[^\\p{L}])с(?:ъс)? ([„\"]?)(\\p{L})")

    // ------------------------------------------------------------------ the lines themselves

    private const val MANNERS = """
Yes, sir? = Да, сър?
At your service, sir. = На Вашите услуги, сър.
Sir? = Сър?
You rang, sir? = Звъняхте ли, сър?
What is it this time, sir? = Какво има този път, сър?
Speak, and I shall pretend to be surprised, sir. = Кажете, сър. Ще се престоря на изненадан.
I was enjoying the silence, sir. Do go on. = Тъкмо се радвах на тишината, сър. Слушам Ви.
Right away, sir. = Веднага, сър.
As you wish, sir. = Както желаете, сър.
Very well, sir. = Много добре, сър.
Of course, sir. = Разбира се, сър.
Certainly, sir. = Непременно, сър.
Very good, sir. = Слушам, сър.
If I must, sir. = Щом се налага, сър.
Naturally, sir. = Естествено, сър.
With boundless joy, sir. = С безкрайна радост, сър.
Since you ask so nicely, sir. = Щом молите така мило, сър.
One moment, sir. = Един момент, сър.
Still on it, sir. = Още работя по въпроса, сър.
I have not forgotten you, sir. = Не съм Ви забравил, сър.
Google is thinking it over, sir. I would not have. = Гугъл още го обмисля, сър. Аз не бих.
Patience, sir. Even I have to ask upstairs. = Търпение, сър. И аз трябва да питам горе.
Let me check, sir. = Сега ще проверя, сър.
Checking now, sir. = Проверявам, сър.
Let me see. = Да видим.
Looking into it, sir. = Гледам, сър.
Done, sir. = Готово, сър.
Cancelled, sir. = Отказано, сър.
Always a pleasure, sir. = Винаги с удоволствие, сър.
Clap twice when you come home, sir. I shall see to the rest. = Плеснете два пъти, като се приберете, сър. Останалото е моя грижа.
Clap twice and I shall be there, sir. = Плеснете два пъти и идвам, сър.
No more applause, then, sir. = Значи край на аплодисментите, сър.
I'm afraid I didn't catch that, sir. = Боя се, че не Ви чух добре, сър.
I'm afraid I can't help with that one, sir. = Боя се, че с това не мога да помогна, сър.
That did not go through, I'm afraid. Would you say it once more, sir? = Нещо се изгуби по пътя. Ще го кажете ли още веднъж, сър?
That did not work, I'm afraid, sir. = За съжаление не се получи, сър.
That did not work, sir. = Не се получи, сър.
I have tried for a while, sir, and it is not finished. What you see on the screen is how far I got. = Опитвах доста, сър, но не е докрай. На екрана виждате докъде стигнах.
I am missing the key to my own mind, sir. Please add it in the settings. = Липсва ми ключът към собствения ми ум, сър. Добавете го в настройките, моля.
Google no longer accepts my key, sir. A new one is needed in the settings. = Гугъл вече не приема ключа ми, сър. Трябва нов, в настройките.
There is no money left behind my key, sir. Simple commands still work. = Зад ключа ми не останаха пари, сър. Простите команди още работят.
Anthropic no longer accepts my key, sir. A new one is needed in the settings. = Антропик вече не приема ключа ми, сър. Трябва нов, в настройките.
Claude is rather busy, sir. Tell me to try again in a moment. = Клод е зает в момента, сър. Кажете ми след малко да пробвам пак.
I have used up my free allowance for the moment, sir. Simple commands still work. = Безплатният ми лимит свърши за момента, сър. Простите команди работят.
My connection to Google returned an error, sir. I have noted it in the log. = Връзката с Гугъл върна грешка, сър. Записах я в дневника.
I cannot reach the network, sir. Simple commands still work. = Нямам връзка с мрежата, сър. Простите команди работят и без нея.
Google is not answering, sir. Tell me to try again, and I shall. = Гугъл не отговаря, сър. Кажете „пробвай пак“ и ще го направя, без да го повтаряте.
Something went wrong on my side, sir. It is in the log. = Нещо при мен се обърка, сър. Записано е в дневника.
Once more, please. = Кажете го пак, моля.
Of what, sir? = За какво, сър?
When, sir? = Кога, сър?
For what time, sir? = За колко часа, сър?
For how long, sir? = За колко време, сър?
Without my full mind I can play music, open apps, call people, remind you of things, set alarms and control the sound and the light. The rest has to wait for my connection, sir. = Без връзка мога да пускам музика, да отварям приложения, да звъня, да напомням, да слагам аларми и да командвам звука и светлината. Останалото чака интернет, сър.
That is beyond me without my connection to Gemini, sir. = Това не мога без връзка с Gemini, сър.
I cannot get the weather, sir. {a} = Не мога да разбера какво е времето, сър.
At your service, sir. All systems are operational. = На Вашите услуги, сър. Всички системи работят.
Good evening, sir. How may I be of service? = Добър вечер, сър. С какво мога да бъда полезен?
At your service, sir. As always, whether you deserve it or not. = На Вашите услуги, сър. Както винаги, заслужено или не.
Ah, sir. I was beginning to enjoy the quiet. = А, сър. Тъкмо почвах да се радвам на тишината.
Oh, splendid. A slider for my personality. What could possibly go wrong, sir? = О, прекрасно. Плъзгач за характера ми. Какво ли може да се обърка, сър?
This is how fast I shall speak, sir. = Ето така бързо ще говоря, сър.
Is this more to your liking, sir? = Така по-добре ли е, сър?
Jarvis is online, sir. Simply say my name. = Джарвис е на линия, сър. Просто кажете името ми.
I shall speak Bulgarian from now on, sir. = Отсега нататък говоря на български, сър.
I shall remember that, sir. = Ще го запомня, сър.
What conversation, sir? = Какъв разговор, сър?
Forgotten, sir. = Забравено, сър.
Added, sir. = Добавено, сър.
Crossed off, sir. = Зачеркнато, сър.
Cleared, sir. = Изчистено, сър.
Protocol {a} is ready, sir. = Протокол „{a}“ е готов, сър.
Gone, sir. = Изтрито, сър.
I shall speak over your alarm, sir. = Ще говоря над алармата Ви, сър.
The song may have you to itself, sir. = Оставям Ви насаме с песента, сър.
Only with your finger from now on, sir. = Отсега нататък само с Вашия пръст, сър.
I do that already, sir. = Вече го правя, сър.
Then anybody who says my name can hear your messages while the phone is locked. Shall I, sir? = Тогава всеки, който каже името ми, ще може да чуе съобщенията Ви на заключен телефон. Да го включа ли, сър?
Very well, sir. No finger needed from now on. = Добре, сър. Отсега нататък без пръст.
I shall look in on you, sir. = Ще наминавам да Ви проверя, сър.
I shall take your word for it, sir. = Ще Ви вярвам на думата, сър.
Forgive me, sir. I shall know you next time. = Простете, сър. Следващия път ще Ви позная.
Not yet, sir. Teach me your voice, and I shall never mistake you for anybody else. = Още не, сър. Научете ме на гласа си и повече няма да Ви сбъркам с никого.
I listen to everybody at the moment, sir. Say "only me", and I shall look closer. = В момента слушам всички, сър. Кажете „слушай само мен“ и ще се вслушам.
In writing everybody sounds the same, sir. = На писмо всички звучат еднакво, сър.
{a} percent you, sir. The rest is the microphone. = {a} процента Вие, сър. Останалото е микрофонът.
I do not believe that we have been introduced. = Мисля, че не сме се запознавали.
You sound almost like yourself, sir. Have you caught a cold? = Звучите почти като себе си, сър. Да не сте настинали?
Your voice is forgotten, sir. I answer to everybody again. = Забравих гласа Ви, сър. Пак отговарям на всички.
I shall listen to everybody, sir. On your own head be it. = Ще слушам всички, сър. На Ваша отговорност.
From now on I answer to nobody but you, sir. = От сега нататък отговарям само на Вас, сър.
My name five times and one sentence, sir. The screen will guide you. = Пет пъти името ми и едно изречение, сър. Екранът ще Ви води.
Two claps, sir, and the screen will tell you what I heard. = Две пляскания, сър, а екранът ще Ви каже какво съм чул.
Let me see, sir. = Да видя, сър.
Let me have a look at you, sir. = Дайте да Ви огледам, сър.
This phone has no other eye, sir. = Този телефон няма друго око, сър.
There is no light on this side, sir. = От тази страна няма светлина, сър.
I see no code, sir. A little closer, perhaps. = Не виждам код, сър. Може би малко по-близо.
One tap, sir, and you are connected. = Едно докосване, сър, и сте свързан.
The photo did not come out, sir. = Снимката не се получи, сър.
The camera would not open, sir. Another app may be holding it. = Камерата не се отвори, сър. Може би я държи друго приложение.
I am blind without your permission, sir. Allow the camera in my settings, and ask me again. = Без Вашето разрешение съм сляп, сър. Разрешете камерата в настройките ми и ме питайте пак.
I see nothing without my connection to Gemini, sir. = Без връзката с Gemini не виждам нищо, сър.
I am at the edge of your screen, sir. = В края на екрана съм, сър.
Out of sight, sir. = Скрих се, сър.
Press Add, sir, and I shall move in. = Натиснете „Добавяне“, сър, и се нанасям.
At the top of your screen from now on, sir. = Оттук нататък съм горе на екрана, сър.
The large orb it is, sir. = Връщам голямото кълбо, сър.
Gemini it is, sir. It works for nothing, and now and then it shows. = Нека е Gemini, сър. Работи безплатно и понякога си личи.
Claude it is, sir. A fifth of a cent for a thought. = Нека е Клод, сър. По една пета от цента за мисъл.
Of course, sir. Nothing but manners from now on. = Разбира се, сър. Отсега нататък само добри обноски.
Back to my usual self, sir. = Отново съм си аз, сър.
Oh, good. I have been saving some of these, sir. = О, чудесно. Пазех си някои реплики, сър.
Finally. You have no idea how long I have been biting my tongue, sir. = Най-после. Нямате представа откога си хапя езика, сър.
I am already at my best, sir. = Вече съм в най-добрата си форма, сър.
A better version of me is on its way, sir. Open the file when it arrives and tap install. = По-добрата ми версия пътува, сър. Отворете файла, щом пристигне, и натиснете „Инсталиране“.
Unlock the phone, sir, and I shall carry on. = Отключете телефона, сър, и продължавам.
Your finger, sir, and I shall do the rest. = Пръстът е от Вас, сър, останалото е от мен.
I would unlock it myself, sir, but nobody has given me fingers. = Сам бих го отключил, сър, но не са ми дали пръсти.
That is for you alone, sir. Unlock the phone, please. = Това е само за Вас, сър. Отключете телефона, моля.
I do not read your letters to strangers, sir. Your finger, please. = Не чета писмата Ви пред непознати, сър. Пръста, моля.
It is still locked, sir. Say the word when it is not. = Още е заключен, сър. Кажете ми, щом го отключите.
There you are, sir. = Заповядайте, сър.
"""

    private const val PHONE = """
Opening {a}, sir. = Отварям {a}, сър.
Shall I call {a}, sir? = Да звънна ли на {a}, сър?
Shall I call {a} on {n}, sir? = Да звънна ли на {a} във {n}, сър?
Shall I video call {a} on {n}, sir? = Да пусна ли видеоразговор с {a} във {n}, сър?
{n} did not open, sir. Nobody has been called. = {n} не се отвори, сър. Никой не е набран.
{n} did not open, sir. Nothing has been sent. = {n} не се отвори, сър. Нищо не е изпратено.
Which one, sir: {a} or {b}? = За кого говорим, сър: {a} или {b}?
Which one, sir? = Кой точно, сър?
Declined, sir. = Отказах, сър.
Declined, sir. I was charming about it. = Отказах, сър. Бях самото очарование.
Gone, sir. They took it rather well. = Няма го вече, сър. Прие го сравнително добре.
Declined. You owe someone an excuse, sir. = Отказах. Дължите някому оправдание, сър.
Nothing new, sir. = Няма нищо ново, сър.
All clear, sir. = Разчистено е, сър.
Reply to {a}: „{t}“ Shall I send it, sir? = Отговор до {a}: „{t}“ Да го изпратя ли, сър?
{n} to {a}: „{t}“ Shall I send it, sir? = {n} до {a}: „{t}“ Да го изпратя ли, сър?
Shall I send it, sir? = Да го изпратя ли, сър?
Message sent, sir. = Изпратено, сър.
{n} would not take the answer, sir. Nothing has been sent. = {n} не прие отговора, сър. Нищо не е изпратено.
There is no app for text messages on this phone, sir. = На този телефон няма приложение за съобщения, сър.
The network has not confirmed that message, sir. It may still go out. = Мрежата не потвърди съобщението, сър. Може все пак да е тръгнало.
There is no signal, sir. The message has not been sent. = Няма обхват, сър. Съобщението не е изпратено.
The network has refused that message, sir. It has not been sent. = Мрежата отказа съобщението, сър. Не е изпратено.
It is written in {w}, sir, but I may not touch the screen. The last tap has to be yours. = Написах го във {w}, сър, но нямам право да пипам екрана. Последното докосване е Ваше.
{w} has not opened that conversation, sir. Nothing has been sent. = {w} не отвори този разговор, сър. Нищо не е изпратено.
It is written in {w}, sir, but its send button does not answer me. One tap from you will do. = Написано е във {w}, сър, но копчето за изпращане не ме слуша. Едно Ваше докосване стига.
One moment, sir. {n} knows people only by name. = Един момент, сър. {n} познава хората само по име.
The message to {a} is ready in {n}, sir, but its send button does not answer me. One tap from you will do. = Съобщението до {a} е готово във {n}, сър, но копчето за изпращане не ме слуша. Едно Ваше докосване стига.
Send the picture to {a} on WhatsApp, sir? = Да изпратя ли снимката на {a} в WhatsApp, сър?
Send {k} pictures to {a} on WhatsApp, sir? = Да изпратя ли {k} снимки на {a} в WhatsApp, сър?
On its way, sir. = Тръгна, сър.
Here it is, sir. = Ето, сър.
Here you are, sir. = Заповядайте, сър.
Here they are, sir. = Ето ги, сър.
Here are the results, sir. = Ето резултатите, сър.
Here is the code, sir. = Ето кода, сър.
Choose where, sir. = Изберете къде, сър.
The mail to {a}, about nothing in particular, is written. Shall I send it, sir? = Имейлът до {a} е готов. Да го изпратя ли, сър?
The mail to {a}, about „{s}“, is written. Shall I send it, sir? = Имейлът до {a} на тема „{s}“ е готов. Да го изпратя ли, сър?
The mail is on its way, sir. = Имейлът пътува, сър.
There is no mail app on this phone, sir. = На този телефон няма приложение за поща, сър.
Filled in, sir. Tap save if it looks right. = Попълнено е, сър. Натиснете „Запазване“, ако е вярно.
Ready when you are, sir. = Готов съм, щом сте готов и Вие, сър.
Copied, sir. = Копирано, сър.
Over here, sir! = Тук съм, сър!
Peace and quiet, sir. = Тишина и спокойствие, сър.
The world may reach you again, sir. = Светът отново има достъп до Вас, сър.
{n} percent, sir. = {n} процента, сър.
Let there be light, sir. = Да бъде светлина, сър.
Lights out, sir. = Угасено, сър.
One tap is all yours, sir. = Едно докосване остава за Вас, сър.
That is the „{a}“ button. Shall I press it, sir? = Това е копчето „{a}“. Да го натисна ли, сър?
That looks like a button that cannot be undone. Shall I press it, sir? = Това копче прилича на път без връщане. Да го натисна ли, сър?
Captured, sir. = Снимах, сър.
Captured, sir. It is in your gallery. = Снимах, сър. В галерията Ви е.
The log is in your downloads, sir. = Дневникът е в „Изтеглени“, сър.
Running a diagnostic, sir. = Проверявам се, сър.
All systems are operational, sir. = Всички системи работят, сър.
A short test, sir, to spare your data. = Кратък тест, сър, за да пестя мобилните данни.
Measuring the connection, sir. Ten seconds. = Меря връзката, сър. Десет секунди.
{d} megabits down and {u} up, sir, with {m} milliseconds of delay. {v*} = {d} мегабита сваляне и {u} качване, сър, със забавяне {m} милисекунди. {v*}
Splendid. = Великолепно.
Perfectly respectable. = Напълно прилично.
Adequate, no more. = Колкото да не е без хич.
I have seen carrier pigeons do better. = Виждал съм и по-бързи пощенски гълъби.
You are on the slower band of the wifi. = На по-бавната честота на безжичната мрежа сте.
"""

    private const val SOUND = """
Back in Black, sir. Mr Stark would approve. = Back in Black, сър. Господин Старк би одобрил.
Iron Man, sir. How very fitting. = Iron Man, сър. Колко уместно.
Shoot to Thrill, sir. Shall I prepare the suit? = Shoot to Thrill, сър. Да приготвя ли костюма?
Highway to Hell. Do mind the speed limit, sir. = Highway to Hell. Само внимавайте с ограничението, сър.
The album {n} by {a}, sir. = Албумът {n} на {a}, сър.
{n} by {a}, sir. = {n} на {a}, сър.
{n}, {a}. Coming right up, sir. = {n}, {a}. Идва веднага, сър.
{n} by {a}. A fine choice, sir. = {n} на {a}. Добър избор, сър.
Some music, sir. = Малко музика, сър.
Half a minute, sir. I am trying them one by one. = Половин минута, сър. Пробвам ги един по един.
Lock the phone first, sir, and then ask me again. = Първо заключете телефона, сър, и ми кажете пак.
I may not speak to your players, sir. The access to notifications is off. = Нямам право да говоря с плейърите Ви, сър. Достъпът до известията е изключен.
None of them listens behind the lock, sir. I shall play it myself. = Никой от тях не ме слуша на заключен телефон, сър. Ще я пускам аз.
{who} will do as I say, sir, even in the dark. = {who} ще ме слуша, сър, дори на тъмен екран.
Let us see what there is, sir. = Да видим какво има, сър.
Music it is, sir. = Музика да бъде, сър.
Let me have a look at your shelves, sir. = Да видя какво имате по рафтовете, сър.
I know one of your playlists by name now, sir. = Вече знам един Ваш плейлист по име, сър.
I know {n} of your playlists by name now, sir. = Вече знам {n} Ваши плейлиста по име, сър.
{n} is on my shelf, sir. Just ask for it. = {n} вече е на рафта ми, сър. Само го поискайте.
I could not read the name of that list, sir. Try once more when there is a network. = Не успях да прочета името на този плейлист, сър. Пробвайте пак, като има мрежа.
I could not read your playlists, sir. = Не успях да прочета плейлистите Ви, сър.
Which playlist, sir: {a}? = Кой плейлист, сър: {a}?
Which playlist, sir: {a} or {b}? = Кой плейлист, сър: {a} или {b}?
I have no list by that name, sir. Did you mean {a}? = Нямам плейлист с такова име, сър. {a} ли имахте предвид?
I have no list by that name, sir. Is it {a} or {b}? = Нямам плейлист с такова име, сър. Да не е {a} или {b}?
That list would not start, sir. = Този плейлист отказа да тръгне, сър.
I have asked {a} for it, sir. = Помолих {a} да го пусне, сър.
Let me look for it, sir. = Сега ще го потърся, сър.
Your favourites, sir. = Любимите Ви, сър.
Spotify insists on {a} instead, sir. = Spotify държи вместо това на {a}, сър.
{a} is being stubborn, sir. {b} it is. = {a} се инати, сър. Минавам на {b}.
Playing, sir. = Пускам, сър.
Let us see what they have for you today, sir. = Да видим какво са приготвили за Вас днес, сър.
Something to watch, sir. = Нещо за гледане, сър.
Leave it to me, sir. = Оставете на мен, сър.
Saved to your favourites, sir. = Запазено в любими, сър.
Shuffled, sir. = Разбъркано, сър.
In order again, sir. = Отново по ред, сър.
Over and over again, sir. = Отново и отново, сър.
On repeat, sir. = На повторение, сър.
No more repeats, sir. = Без повторения, сър.
It will play on, sir. = Ще продължи да свири, сър.
I shall turn it off in an hour, sir. Sleep well. = Ще спра звука след час, сър. Лека нощ.
I shall turn it off in {n} minutes, sir. Sleep well. = Ще спра звука след {n} минути, сър. Лека нощ.
This is {a} by {b}, sir. = Това е {a} на {b}, сър.
This is {a}, sir. = Това е {a}, сър.
Let us have a listen, sir. = Да чуем, сър.
Shazam will know, sir. = Shazam ще знае, сър.
The radio is not on, sir. = Радиото не е пуснато, сър.
On the air, sir. = В ефир, сър.
I am listening, sir. Say stop the recording when you have finished. = Слушам, сър. Кажете „спри записа“, когато свършите.
Recording, sir. Tell me when it is over, and I shall write up the notes. = Записвам, сър. Кажете ми, като свърши, и ще приготвя записките.
Got it, sir. I am writing up the notes. = Записах, сър. Пиша записките.
I cannot reach my mind just now, sir. The recording is safe, and I shall write it up later. = В момента нямам връзка с ума си, сър. Записът е на сигурно място, ще го обработя по-късно.
Your notes are ready, sir. = Записките Ви са готови, сър.
Scene {s}, take {t}. Ready, sir. = Сцена {s}, дубъл {t}. Готово, сър.
Scene {s}, take {t}. = Сцена {s}, дубъл {t}.
The slate is ready, sir. = Клапата е готова, сър.
Take {n} it is, sir. = Дубъл {n} да бъде, сър.
A clean slate, sir. Quite literally. = На чисто, сър. Буквално.
The prompter is ready, sir. Tap the screen and it rolls. = Суфльорът е готов, сър. Докоснете екрана и тръгва.
"""

    private const val HOUSE = """
Noted, sir. = Записано, сър.
Noted, sir. {t}. = Записано, сър, за {t}.
It is in your calendar, sir. = В календара Ви е, сър.
You already have one for {t}, sir. One will do. = Вече имате аларма за {t}, сър. Една стига.
Set for {t}, sir. = Нагласена е за {t}, сър.
Alarm set for {t}, sir, {u*}. = Алармата е за {t}, сър, {u*}.
The battery is at {n} percent, though. Do plug the phone in. = Батерията обаче е на {n} процента. Включете телефона да се зарежда.
The battery is at {n} percent, though. It will not live to see that. = Батерията обаче е на {n} процента. Няма да го доживее.
At {n} percent the battery will be the first of you to fall asleep. = С {n} процента батерията ще заспи преди Вас.
None of them is switched on, sir. = Нито една не е включена, сър.
None of them is switched on. = Нито една не е включена.
The next one rings at {t}, sir, {u*}. = Следващата звъни в {t}, сър, {u*}.
The next one rings at {t}, {u*}. = Следващата звъни в {t}, {u*}.
in {d} days = след {d} дни
in {d} day = след {d} дни
in {h} hours = след {h} часа
in {h} hour = след {h} часа
in {m} minutes = след {m} минути
in {m} minute = след {m} минути
in {h} hours and {m} minutes = след {h} часа и {m} минути
in {h} hour and {m} minutes = след {h} часа и {m} минути
Counting down, sir. = Отброявам, сър.
Very good, sir. I shall see to it. = Слушам, сър. Имам грижата.
So this is home. Noted, sir. = Значи това е домът. Запомних, сър.
Noted, sir. The car is here. = Запомних, сър. Колата е тук.
Noted, sir. The car is on {a}. = Запомних, сър. Колата е на {a}.
This way to the car, sir. = Насам към колата, сър.
Driving mode, sir. {p} is up, and I shall read you your messages. = Режим шофиране, сър. {p} е пуснат, а аз ще Ви чета съобщенията.
Driving mode, sir. {p} is up. = Режим шофиране, сър. {p} е пуснат.
Driving mode, sir. I shall read your messages; you mind the road. = Режим шофиране, сър. Аз чета съобщенията, Вие гледате пътя.
Driving mode, sir, but {p} would not open. = Режим шофиране, сър, но {p} отказа да се отвори.
Welcome back, sir. = Добре дошли, сър.
Waze is showing what it has found, sir. One tap on the right one is left to you. = Waze показва какво е намерил, сър. Остава да докоснете вярното.
Plotting a course, sir. = Чертая маршрута, сър.
Plotting a course to {a}, sir. = Чертая маршрут до {a}, сър.
Here it is, sir. Waze only wants your word to set off. = Ето го, сър. Waze чака само знак да тръгне.
Noted, sir. I shall act surprised when you ask. = Записано, сър. Ще се престоря на изненадан, като ме питате.
Noted. One of us has to know, sir. = Записано. Един от нас двамата трябва да знае, сър.
Filed under things you will ask me again, sir. = Прибрах го при нещата, за които пак ще ме питате, сър.
You have not told me, sir. = Не сте ми казвали, сър.
You have not told me, sir. My talents end at the wall of your pocket. = Не сте ми казвали, сър. Талантите ми свършват там, където почва джобът Ви.
A mystery, sir. You never said. = Загадка, сър. Никога не сте казвали.
You have not entrusted me with anything yet, sir. = Още нищо не сте ми поверявали, сър.
1 thing, sir. They are on the screen. = Едно нещо, сър. На екрана е.
{n} things, sir. They are on the screen. = {n} неща, сър. На екрана са.
{n} minutes of peace, sir. I shall turn away Instagram and its friends. = {n} минути спокойствие, сър. Инстаграм и компания ще почакат отвън.
As you wish, sir. {n} minutes is still better than none. = Както желаете, сър. И {n} минути са по-добре от нищо.
Time is up, sir. {n} minutes of honest work. {s*} = Времето изтече, сър. {n} минути честен труд. {s*}
Not a single lapse. Impressive. = Нито едно провинение. Впечатляващо.
One small lapse, which I have already forgotten. = Едно малко провинение, което вече забравих.
You reached for your apps {n} times. It stays between us. = Посегнахте към приложенията {n} пъти. Ще си остане между нас.
You tried to escape {n} times, sir. I kept count. = Опитахте да избягате {n} пъти, сър. Броях.
I believe we had an agreement, sir. {n} minutes left. = Мисля, че имахме уговорка, сър. Остават {n} минути.
{a} will survive without you for {n} more minutes, sir. = {a} ще оцелее без Вас още {n} минути, сър.
Not yet, sir. {n} minutes to go. = Още не, сър. Остават {n} минути.
With respect, sir, put the phone down. = С цялото ми уважение, сър, оставете телефона.
Nothing has happened on {a} that cannot wait {n} minutes. = В {a} не се е случило нищо, което да не почака {n} минути.
It was not on, sir. = Не беше включен, сър.
Very well, sir. I speak only for myself again. = Много добре, сър. Отново говоря само от свое име.
The television is at our disposal, sir. Tell me what to play on it. = Телевизорът е на наше разположение, сър. Кажете какво да пусна.
Let me find the television, sir. It will show a code, type it in here. = Да намеря телевизора, сър. Ще покаже код, въведете го тук.
It is already off, sir. = Вече е изключен, сър.
The television is off, sir. = Телевизорът е изключен, сър.
The television is on, sir. = Телевизорът е включен, сър.
{a}, on the big screen, sir. = {a}, на големия екран, сър.
It is on its way to the television, sir. = Пътува към телевизора, сър.
Typed, sir. = Написано, сър.
Muted, sir. = Без звук, сър.
"""

    private const val MORNING = """
Sir, the battery is down to {n} percent. A charger would be wise. = Сър, батерията падна на {n} процента. Едно зарядно би било разумно.
Sir, the battery is at {n} percent and your alarm is {h} hours away. {r*} = Сър, батерията е на {n} процента, а до алармата има {h} часа. {r*}
Please plug the phone in. = Включете телефона да се зарежда, моля.
One of them will not make it. = Едното няма да дочака другото.
At this rate I shall be dead before you are awake. = Така ще угасна, преди да сте се събудили.
What shall I do with it, sir? = Какво да направя с това, сър?
An unknown number is calling, sir. = Звъни непознат номер, сър.
An unknown number, sir. How thrilling. = Непознат номер, сър. Какво вълнение.
Nobody you know, sir. They seem optimistic. = Никой познат, сър. Но звъни с надежда.
{a} is calling, sir. = Звъни {a}, сър.
{a} is calling, sir. Look busy. = Звъни {a}, сър. Правете се на зает.
It is {a}, sir. Brace yourself. = {a} е, сър. Дръжте се.
A message from {a} on {b}, sir. = Съобщение от {a} в {b}, сър.
A message from {a}. = Съобщение от {a}.
Shall I reply, sir? = Да отговоря ли, сър?
Sir, you wished to be reminded: „{a}“ = Сър, помолихте да Ви напомня: {a}.
Time to rise. = Време е за ставане.
The horizontal part of your day is over. = Хоризонталната част от деня Ви приключи.
Your bed has been informed of your departure. = Леглото Ви е уведомено, че го напускате.
Do try to look alive. = Опитайте поне да изглеждате буден.
Sir, it is {t}. Your alarm is ringing. = Сър, часът е {t}. Алармата Ви звъни.
Sir, it is {t}. You asked to be disturbed. = Сър, часът е {t}. Помолихте да бъдете обезпокоен.
It is {t}, sir. You wanted noise at this hour. Here it is. = Часът е {t}, сър. Искахте шум в този час. Заповядайте.
Good morning, sir. = Добро утро, сър.
Good morning, sir. It is {t}. Time to rise. = Добро утро, сър. Часът е {t}. Време е за ставане.
Tomorrow, sir. = Утре, сър.
Sir, it is {t}. Your alarm is still ringing. = Сър, часът е {t}. Алармата Ви още звъни.
A gentle reminder, sir: it is {t}. = Леко напомняне, сър: часът е {t}.
Sir, five minutes have gone by. Do get up, please. = Сър, минаха пет минути. Станете, моля.
It is {t}, sir. I must insist. = Часът е {t}, сър. Настоявам.
Sir, the morning is slipping away. It is {t}. = Сър, утрото се изплъзва. Часът е {t}.
It is {t}, sir. Your day is waiting. = Часът е {t}, сър. Денят Ви чака.
Sir, I shall keep trying. It is {t}. = Сър, няма да се откажа. Часът е {t}.
It is {t}, sir. I shall leave you to the music. = Часът е {t}, сър. Оставям Ви на музиката.
Sir, the song has made its point. It is your turn. = Сър, песента каза каквото имаше. Ваш ред е.
It is {t}, sir. I remain hopeful. = Часът е {t}, сър. Не губя надежда.
Sir. I have been patient for five minutes. I do not recommend a sixth. = Сър. Търпелив съм от пет минути. Не препоръчвам шеста.
I have seen glaciers with more ambition, sir. It is {t}. = Виждал съм ледници с повече амбиция, сър. Часът е {t}.
Shall I read you the terms and conditions of your phone contract, sir? All of them? = Да Ви прочета ли общите условия на мобилния оператор, сър? Всичките?
It is {t}. The day has begun without you, sir. It sends its regards. = Часът е {t}. Денят започна без Вас, сър. Праща поздрави.
At this point, sir, I am no longer an assistant. I am a witness. = Вече не съм асистент, сър. Аз съм свидетел.
I give up, sir. The song may have you. = Предавам се, сър. Песента е Ваша.
Rise and shine, sir. Or merely rise. I shall not ask for miracles. = Ставайте и блестете, сър. Или поне ставайте. Чудеса не искам.
It is {t}. The bed has filed a complaint, sir. It would like some time alone. = Часът е {t}. Леглото подаде жалба, сър. Иска малко време за себе си.
Five minutes, sir. You are losing to a pillow, and it has no arms. = Пет минути, сър. Губите от възглавница, а тя дори няма ръце.
I have checked your pulse from here, sir. Regrettably, you have no excuse. It is {t}. = Проверих пулса Ви оттук, сър. За съжаление нямате оправдание. Часът е {t}.
Somewhere a rooster is taking notes, sir. On what not to do. = Някъде един петел си води записки, сър. Как не се прави.
It is {t}. I have told the world that you are in a meeting, sir. With a mattress. = Часът е {t}. Казах на света, че сте на среща, сър. С един матрак.
Sir, archaeologists have called. They would like to know when the site will be free. = Сър, обадиха се археолози. Питат кога ще се освободи обектът.
Very well, sir. I shall wake you for the next ice age. = Добре, сър. Ще Ви събудя за следващия ледников период.
Forgive me, sir. Are you really up? = Простете, сър. Наистина ли станахте?
Merely checking, sir. Vertical, or was that wishful thinking? = Само проверявам, сър. Прав ли сте, или беше добро намерение?
You told me you were up, sir. The phone has seen no evidence of it. = Казахте, че сте станали, сър. Телефонът не е видял доказателства.
Sir? You sounded awake. I was fooled for a full five minutes. = Сър? Звучахте буден. Цели пет минути Ви вярвах.
Sir, without an answer I shall have to call the song back. = Сър, без отговор ще трябва да върна песента.
Silence. I feared as much, sir. The song is coming back. = Тишина. От това се боях, сър. Песента се връща.
Very well, sir. You leave me no choice but the music. = Добре, сър. Не ми оставяте друг избор освен музиката.
Another alarm, sir. It is {t}. = Още една аларма, сър. Часът е {t}.
Another alarm, sir. Evidently you did not trust yourself. = Още една аларма, сър. Явно не сте си имали доверие.
It is {t}, sir. You set this one as well. I merely enforce it. = Часът е {t}, сър. И тази сте я сложили Вие. Аз само изпълнявам.
Again, sir? One of us has gone back to bed, and it was not me. = Пак ли, сър? Един от нас се е върнал в леглото и не съм аз.
Splendid, sir. The day is yours. = Прекрасно, сър. Денят е Ваш.
Vertical, sir? I am proud of us both. = Изправен, сър? Гордея се и с двама ни.
Welcome back to the living, sir. = Добре дошли сред живите, сър.
And without a crane, sir. Remarkable. = И то без кран, сър. Забележително.
As you wish, sir. I shall be back shortly. = Както желаете, сър. Ще се върна скоро.
A few minutes, sir. The bed sends its thanks. = Няколко минути, сър. Леглото благодари.
Very well, sir. I shall pretend that I did not hear that. = Добре, сър. Ще се престоря, че не съм чул.
Dramatic, sir. = Драматично е, сър.
Snow, sir. = Сняг, сър.
Wet out there, sir. = Мокро е навън, сър.
Foggy, sir. = Мъгла, сър.
Freezing, sir. = Мраз, сър.
Rather cold, sir. = Студеничко е, сър.
On the cool side, sir. = Хладно е, сър.
Pleasant, sir. = Приятно е, сър.
Warm, sir. = Топло е, сър.
Rather hot, sir. = Жега, сър.
"""
}
