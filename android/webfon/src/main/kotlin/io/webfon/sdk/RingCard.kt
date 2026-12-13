package io.webfon.sdk

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Vibrator
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * An agent's call ringing over the app, the widget's ring card (IncomingCall.vue) drawn natively: who calls, decline and
 * answer, at the bottom of the screen and above the keyboard.
 *
 * `call`: the `incoming_call` frame's data. `onExpire`: its time is up with no `call_ended` (the socket was down).
 */
internal class RingCard(
    val callId: String, call: JSONObject, onDecline: () -> Unit, onAnswer: () -> Unit, private val onExpire: () -> Unit,
) {
    private val context = Screens.context
    private val night = Screens.night()
    private val card = card(call, onDecline, onAnswer)
    private val frame = FrameLayout(context).apply {
        // Room for the card's shadow.
        setPadding(dp(12), dp(12), dp(12), dp(12))
        clipToPadding = false
        addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val overlay = Overlay(frame, ::place)
    private var expiry: Job? = null
    private var ringing: Job? = null

    init {
        ViewCompat.setAccessibilityPaneTitle(card, card.contentDescription)   // said as it comes
        Screens.add(overlay)
        animate(300, step = {
            card.alpha = it
            card.translationY = Screens.dp(12) * (1 - it)
        })
        ring()
        last(call)
    }

    /** The time the ring has left, from the frame: again when the socket reconnects mid-ring. */
    fun last(call: JSONObject) {
        expiry?.cancel()
        expiry = scope.launch {
            delay(((call.optDouble("ring_timeout", 30.0) + 2) * 1000).toLong())
            onExpire()
        }
    }

    fun dismiss() {
        expiry?.cancel()
        ringing?.cancel()
        overlay.touchable = false
        animate(200, step = { card.alpha = 1 - it }) { overlay.dismiss() }
    }

    private fun place(area: Area): Rect {
        val width = min(area.width - area.bars.left - area.bars.right, dp(420 + 24))
        frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val left = area.bars.left + (area.width - area.bars.left - area.bars.right - width) / 2
        val bottom = area.height - max(area.bars.bottom, area.keyboard) + dp(4)   // 8 under the card
        return Rect(left, bottom - frame.measuredHeight, left + width, bottom)
    }

    /**
     * The widget's double ring every 3 s with a vibration, as a ringtone: the ringer's volume, the vibration alone on a phone
     * set to vibrate, neither on a silent one. The sound the app plays goes on.
     */
    @Suppress("DEPRECATION")   // one way to vibrate for every Android
    private fun ring() {
        val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val player: MediaPlayer? = MediaPlayer.create(context, R.raw.webfon_ring, sound, audio.generateAudioSessionId())
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        vibrator.vibrate(longArrayOf(0, 400, 200, 400, 2000), 0, sound)
        ringing = scope.launch {
            try {
                while (true) {
                    player?.start()
                    delay(3_000)
                }
            } finally {
                vibrator.cancel()
                player?.release()
            }
        }
    }

    // Views

    private fun card(call: JSONObject, onDecline: () -> Unit, onAnswer: () -> Unit): View {
        val agent = call.optJSONObject("agent")
        val (incoming, answer, decline) = RingTexts.of(Locale.getDefault().toLanguageTag())
        val name = agent?.text("name") ?: "Webfon"
        val title = agent?.text("title")?.ifEmpty { null } ?: incoming
        val ink = if (night) Color.WHITE else Color.BLACK
        val who = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(name, 17f, ink).apply { typeface = Typeface.DEFAULT_BOLD })
            addView(label(title, 12f, ink and 0x99FFFFFF.toInt()))
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = Screens.dp(34)
                setColor(if (night) 0xFF2C2C2E.toInt() else Color.WHITE)
            }
            elevation = Screens.dp(6)
            contentDescription = "$name, $title"
            addView(avatar(name, agent?.text("avatar")), LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(who, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12); marginEnd = dp(12) })
            addView(Glyph(context, 48, 0xFFFF3B30.toInt(), Shape.handset, 135f, label = decline, onTap = onDecline))
            addView(Glyph(context, 48, 0xFF34C759.toInt(), Shape.handset, label = answer, onTap = onAnswer), LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(12) })
        }
    }

    private fun label(text: String, size: Float, color: Int) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** The agent's initials (appStore.js initialsOf) until the photo is in. */
    private fun avatar(name: String, url: String?): View {
        val letters = name.split(Regex("\\s+")).mapNotNull { word -> word.firstOrNull(Char::isLetter) }
        val initials = TextView(context).apply {
            text = listOfNotNull(letters.firstOrNull(), letters.drop(1).lastOrNull()).joinToString("").uppercase()
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF34C759.toInt())
        }
        val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        if (!url.isNullOrEmpty()) scope.launch {
            val image = withContext(Dispatchers.IO) {
                try {
                    http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.bytes() }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                } catch (e: Exception) { null }
            }
            photo.setImageBitmap(image)
        }
        return FrameLayout(context).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
            }
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(initials)
            addView(photo)
        }
    }

    private fun dp(value: Int) = Screens.dp(value).toInt()
}

/**
 * The card's texts in the widget's languages, from its catalogue (webfon-app `public/locales`: `call.incoming`, `call.answer`,
 * `call.decline`).
 */
internal object RingTexts {
    fun of(language: String) = all[language.substringBefore('-').lowercase()] ?: all.getValue("en")

    val all = mapOf(
        "af" to listOf("Bel u…", "Antwoord", "Weier"),
        "am" to listOf("እየደወለልዎ ነው…", "መልስ", "ውድቅ አድርግ"),
        "ar" to listOf("يتصل بك…", "رد", "رفض"),
        "az" to listOf("Sizə zəng edilir…", "Cavab ver", "Rədd et"),
        "be" to listOf("Вам тэлефануюць…", "Адказаць", "Адхіліць"),
        "bg" to listOf("Обаждат Ви се…", "Приемане", "Отхвърляне"),
        "bn" to listOf("আপনাকে কল করছে…", "উত্তর দিন", "প্রত্যাখ্যান"),
        "bs" to listOf("Zove vas…", "Odgovori", "Odbij"),
        "ca" to listOf("Us estan trucant…", "Respon", "Rebutja"),
        "cs" to listOf("Volá vám…", "Přijmout", "Odmítnout"),
        "da" to listOf("Ringer til dig…", "Besvar", "Afvis"),
        "de" to listOf("Ruft Sie an…", "Annehmen", "Ablehnen"),
        "el" to listOf("Σας καλεί…", "Απάντηση", "Απόρριψη"),
        "en" to listOf("Calling You…", "Answer", "Decline"),
        "es" to listOf("Le están llamando…", "Responder", "Rechazar"),
        "et" to listOf("Teile helistatakse…", "Vasta", "Keeldu"),
        "fa" to listOf("در حال تماس با شما…", "پاسخ", "رد"),
        "fi" to listOf("Soittaa sinulle…", "Vastaa", "Hylkää"),
        "fr" to listOf("Vous appelle…", "Répondre", "Refuser"),
        "ga" to listOf("Ag glaoch ort…", "Freagair", "Diúltaigh"),
        "gu" to listOf("તમને કૉલ આવી રહ્યો છે…", "જવાબ આપો", "નકારો"),
        "he" to listOf("מתקשרים אליך…", "מענה", "דחייה"),
        "hi" to listOf("आपको कॉल आ रही है…", "कॉल उठाएँ", "अस्वीकार करें"),
        "hr" to listOf("Zove vas…", "Odgovori", "Odbij"),
        "hu" to listOf("Önt hívják…", "Fogadás", "Elutasítás"),
        "hy" to listOf("Զանգում են Ձեզ…", "Պատասխանել", "Մերժել"),
        "id" to listOf("Memanggil Anda…", "Jawab", "Tolak"),
        "is" to listOf("Hringir í þig…", "Svara", "Hafna"),
        "it" to listOf("Chiamata in arrivo…", "Rispondi", "Rifiuta"),
        "ja" to listOf("着信中…", "応答", "拒否"),
        "ka" to listOf("გირეკავთ…", "პასუხი", "უარყოფა"),
        "kk" to listOf("Сізге қоңырау шалуда…", "Жауап беру", "Қабылдамау"),
        "km" to listOf("កំពុងហៅមកលោកអ្នក…", "ឆ្លើយ", "បដិសេធ"),
        "kn" to listOf("ನಿಮಗೆ ಕರೆ ಮಾಡುತ್ತಿದ್ದಾರೆ…", "ಉತ್ತರಿಸಿ", "ತಿರಸ್ಕರಿಸಿ"),
        "ko" to listOf("전화 수신 중…", "받기", "거절"),
        "lt" to listOf("Jums skambina…", "Atsiliepti", "Atmesti"),
        "lv" to listOf("Jums zvana…", "Atbildēt", "Noraidīt"),
        "mk" to listOf("Ве повикува…", "Одговори", "Одбиј"),
        "ml" to listOf("നിങ്ങളെ വിളിക്കുന്നു…", "സ്വീകരിക്കുക", "നിരസിക്കുക"),
        "mn" to listOf("Танд залгаж байна…", "Хариулах", "Татгалзах"),
        "mr" to listOf("तुम्हाला कॉल करत आहे…", "उत्तर द्या", "नाकारा"),
        "ms" to listOf("Memanggil Anda…", "Jawab", "Tolak"),
        "my" to listOf("သင့်ကို ခေါ်ဆိုနေသည်…", "ဖြေရန်", "ငြင်းရန်"),
        "ne" to listOf("तपाईंलाई कल आउँदैछ…", "उठाउनुहोस्", "अस्वीकार गर्नुहोस्"),
        "nl" to listOf("Belt u…", "Opnemen", "Weigeren"),
        "nb" to listOf("Ringer deg…", "Svar", "Avvis"),
        "pa" to listOf("ਤੁਹਾਨੂੰ ਕਾਲ ਆ ਰਹੀ ਹੈ…", "ਜਵਾਬ ਦਿਓ", "ਅਸਵੀਕਾਰ ਕਰੋ"),
        "pl" to listOf("Dzwoni do Ciebie…", "Odbierz", "Odrzuć"),
        "pt" to listOf("Está a ligar-lhe…", "Atender", "Recusar"),
        "ro" to listOf("Vă sună…", "Răspundeți", "Respingeți"),
        "ru" to listOf("Вам звонят…", "Ответить", "Отклонить"),
        "si" to listOf("ඔබව අමතමින්…", "පිළිතුරු දෙන්න", "ප්‍රතික්ෂේප කරන්න"),
        "sk" to listOf("Volá vám…", "Prijať", "Odmietnuť"),
        "sl" to listOf("Kliče vas…", "Sprejmi", "Zavrni"),
        "sq" to listOf("Po ju telefonon…", "Përgjigju", "Refuzo"),
        "sr" to listOf("Позива вас…", "Јави се", "Одбиј"),
        "sv" to listOf("Ringer dig…", "Svara", "Avvisa"),
        "sw" to listOf("Anakupigia…", "Pokea", "Kataa"),
        "ta" to listOf("உங்களை அழைக்கிறார்…", "பதிலளி", "நிராகரி"),
        "te" to listOf("మీకు కాల్ చేస్తున్నారు…", "జవాబివ్వండి", "తిరస్కరించండి"),
        "th" to listOf("สายเรียกเข้า…", "รับสาย", "ปฏิเสธ"),
        "tr" to listOf("Sizi Arıyor…", "Cevapla", "Reddet"),
        "uk" to listOf("Вам телефонують…", "Відповісти", "Відхилити"),
        "ur" to listOf("آپ کو کال آ رہی ہے…", "جواب دیں", "مسترد کریں"),
        "uz" to listOf("Sizga qoʻngʻiroq qilinmoqda…", "Javob berish", "Rad etish"),
        "vi" to listOf("Đang gọi cho bạn…", "Trả lời", "Từ chối"),
        "zh" to listOf("来电中…", "接听", "拒绝"),
    )
}
