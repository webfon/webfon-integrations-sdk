import AudioToolbox
import UIKit

/// An agent's call ringing over the app, the widget's ring card (IncomingCall.vue) drawn natively: who calls, decline
/// and answer, at the bottom of the screen and above the keyboard. Its own window keeps it over whatever the app
/// presents meanwhile; a touch beside the card is the app's.
@MainActor
final class RingCard {
    let callId: String
    private let window: RingWindow
    private let card: UIView
    private var sound: SystemSoundID = 0
    private var ringing: Task<Void, Never>?
    private var expiry: Task<Void, Never>?
    private let onExpire: () -> Void

    /// `call`: the `incoming_call` frame's data. `onExpire`: its time is up with no `call_ended` (the socket was down).
    init(callId: String, call: [String: Any], over host: UIWindow, scene: UIWindowScene,
         onDecline: @escaping () -> Void, onAnswer: @escaping () -> Void, onExpire: @escaping () -> Void) {
        self.callId = callId
        self.onExpire = onExpire
        let agent = call["agent"] as? [String: Any]
        let texts = RingTexts.of(Locale.preferredLanguages.first ?? "en")
        let name = agent?["name"] as? String ?? "Webfon"
        let title = (agent?["title"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? texts.incoming
        card = Self.card(name: name, title: title, avatar: (agent?["avatar"] as? String).flatMap(URL.init(string:)),
                         decline: Self.button("phone.down.fill", .systemRed, texts.decline, onDecline),
                         answer: Self.button("phone.fill", .systemGreen, texts.answer, onAnswer))
        let controller = RingController(host: host, bar: scene.statusBarManager)
        window = RingWindow(windowScene: scene)
        window.windowLevel = .normal + 1
        window.rootViewController = controller
        window.overrideUserInterfaceStyle = host.traitCollection.userInterfaceStyle   // the app's theme, not the phone's
        window.isHidden = false

        let view = controller.view!
        view.addSubview(card)
        let width = card.widthAnchor.constraint(equalTo: view.safeAreaLayoutGuide.widthAnchor, constant: -24)
        width.priority = .defaultHigh
        NSLayoutConstraint.activate([
            width,
            card.widthAnchor.constraint(lessThanOrEqualToConstant: 420),
            card.centerXAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerXAnchor),
            card.bottomAnchor.constraint(equalTo: view.keyboardLayoutGuide.topAnchor, constant: -8),
        ])
        view.layoutIfNeeded()
        card.alpha = 0
        card.transform = UIAccessibility.isReduceMotionEnabled ? .identity : CGAffineTransform(translationX: 0, y: 26)
        UIView.animate(withDuration: 0.45, delay: 0, usingSpringWithDamping: 0.8, initialSpringVelocity: 0, options: .allowUserInteraction) { [card] in
            card.alpha = 1
            card.transform = .identity
        }
        UIAccessibility.post(notification: .screenChanged, argument: card)
        ring()
        last(call)
    }

    /// The time the ring has left, from the frame: again when the socket reconnects mid-ring.
    func last(_ call: [String: Any]) {
        let left = call["ring_timeout"] as? Double ?? 30
        expiry?.cancel()
        expiry = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64((left + 2) * 1_000_000_000))
            if !Task.isCancelled { self?.onExpire() }
        }
    }

    func dismiss() {
        expiry?.cancel()
        ringing?.cancel()
        AudioServicesDisposeSystemSoundID(sound)   // mid-ring too
        window.isUserInteractionEnabled = false
        UIView.animate(withDuration: 0.2, animations: { [card] in card.alpha = 0 }, completion: { [window] _ in
            window.isHidden = true
            window.windowScene = nil   // the scene keeps a hidden window otherwise
        })
    }

    /// The widget's double ring every 3 s with a vibration, as an alert sound: the ringer's volume, the vibration alone
    /// on a silenced phone, and the app's audio session and the music playing stay as they are.
    private func ring() {
        guard let url = Bundle.module.url(forResource: "ring", withExtension: "wav") else { return }
        AudioServicesCreateSystemSoundID(url as CFURL, &sound)
        ringing = Task { [sound] in
            while !Task.isCancelled {
                AudioServicesPlayAlertSound(sound)
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    // MARK: Views

    private static func card(name: String, title: String, avatar: URL?, decline: UIView, answer: UIView) -> UIView {
        let nameLabel = label(name, .headline, .label)
        let titleLabel = label(title, .caption1, .secondaryLabel)
        let who = UIStackView(arrangedSubviews: [nameLabel, titleLabel])
        who.axis = .vertical
        who.spacing = 2
        who.isAccessibilityElement = true
        who.accessibilityLabel = "\(name), \(title)"
        let row = UIStackView(arrangedSubviews: [avatarView(name, avatar), who, decline, answer])
        row.alignment = .center
        row.spacing = 12
        row.translatesAutoresizingMaskIntoConstraints = false

        let blur = UIVisualEffectView(effect: UIBlurEffect(style: .systemThickMaterial))
        blur.layer.cornerRadius = 34
        blur.clipsToBounds = true
        blur.translatesAutoresizingMaskIntoConstraints = false
        blur.contentView.addSubview(row)
        let card = UIView()
        card.translatesAutoresizingMaskIntoConstraints = false
        card.maximumContentSizeCategory = .accessibilityLarge
        card.layer.shadowOpacity = 0.22
        card.layer.shadowRadius = 18
        card.layer.shadowOffset = CGSize(width: 0, height: 8)
        card.addSubview(blur)
        NSLayoutConstraint.activate([
            blur.topAnchor.constraint(equalTo: card.topAnchor),
            blur.bottomAnchor.constraint(equalTo: card.bottomAnchor),
            blur.leadingAnchor.constraint(equalTo: card.leadingAnchor),
            blur.trailingAnchor.constraint(equalTo: card.trailingAnchor),
            card.heightAnchor.constraint(greaterThanOrEqualToConstant: 68),
            row.topAnchor.constraint(equalTo: blur.contentView.topAnchor, constant: 10),
            row.bottomAnchor.constraint(equalTo: blur.contentView.bottomAnchor, constant: -10),
            row.leadingAnchor.constraint(equalTo: blur.contentView.leadingAnchor, constant: 12),
            row.trailingAnchor.constraint(equalTo: blur.contentView.trailingAnchor, constant: -12),
        ])
        return card
    }

    private static func label(_ text: String, _ style: UIFont.TextStyle, _ color: UIColor) -> UILabel {
        let label = UILabel()
        label.text = text
        label.font = .preferredFont(forTextStyle: style)
        label.adjustsFontForContentSizeCategory = true
        label.textColor = color
        return label
    }

    /// The agent's initials (appStore.js initialsOf) until the photo is in.
    private static func avatarView(_ name: String, _ url: URL?) -> UIView {
        let letters = name.split(whereSeparator: \.isWhitespace).compactMap { $0.first(where: \.isLetter) }
        let initials = UILabel()
        initials.text = ([letters.first, letters.count > 1 ? letters.last : nil].compactMap { $0 }.map(String.init).joined()).uppercased()
        initials.font = .systemFont(ofSize: 16, weight: .semibold)
        initials.textColor = .white
        initials.textAlignment = .center
        initials.backgroundColor = .systemGreen
        initials.layer.cornerRadius = 22
        initials.clipsToBounds = true
        let photo = UIImageView()
        photo.contentMode = .scaleAspectFill
        photo.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        initials.addSubview(photo)
        size(initials, 44)
        if let url {
            Task { [weak photo] in
                guard let (data, _) = try? await URLSession.shared.data(from: url) else { return }
                photo?.image = UIImage(data: data)
            }
        }
        return initials
    }

    private static func button(_ symbol: String, _ color: UIColor, _ label: String, _ action: @escaping () -> Void) -> UIButton {
        var config = UIButton.Configuration.filled()
        config.image = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 18, weight: .semibold))
        config.baseBackgroundColor = color
        config.baseForegroundColor = .white
        config.cornerStyle = .capsule
        config.contentInsets = .zero
        let button = UIButton(configuration: config, primaryAction: UIAction { _ in action() })
        button.accessibilityLabel = label
        size(button, 48)
        return button
    }

    private static func size(_ view: UIView, _ side: CGFloat) {
        view.setContentCompressionResistancePriority(.required, for: .horizontal)
        NSLayoutConstraint.activate([view.widthAnchor.constraint(equalToConstant: side), view.heightAnchor.constraint(equalToConstant: side)])
    }
}

private final class RingWindow: UIWindow {
    /// A touch makes its window the key one: the widget would open in this one and go with the card.
    override var canBecomeKey: Bool { false }

    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        let hit = super.hitTest(point, with: event)
        return hit === rootViewController?.view || hit === self ? nil : hit
    }
}

/// The window covers the screen: the status bar and the orientations stay the app's.
private final class RingController: UIViewController {
    private weak var host: UIWindow?
    private let barStyle: UIStatusBarStyle
    private let barHidden: Bool

    init(host: UIWindow, bar: UIStatusBarManager?) {
        self.host = host
        barStyle = bar?.statusBarStyle ?? .default
        barHidden = bar?.isStatusBarHidden ?? false
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { nil }

    override var preferredStatusBarStyle: UIStatusBarStyle { barStyle }
    override var prefersStatusBarHidden: Bool { barHidden }
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask { host?.rootViewController?.supportedInterfaceOrientations ?? .all }
}

/// The card's texts in the widget's languages, from its catalogue (webfon-app `public/locales`: `call.incoming`,
/// `call.answer`, `call.decline`).
enum RingTexts {
    static func of(_ language: String) -> (incoming: String, answer: String, decline: String) {
        let texts = all[String(language.prefix { $0 != "-" }).lowercased()] ?? all["en"]!
        return (texts[0], texts[1], texts[2])
    }

    static let all: [String: [String]] = [
        "af": ["Bel u…", "Antwoord", "Weier"],
        "am": ["እየደወለልዎ ነው…", "መልስ", "ውድቅ አድርግ"],
        "ar": ["يتصل بك…", "رد", "رفض"],
        "az": ["Sizə zəng edilir…", "Cavab ver", "Rədd et"],
        "be": ["Вам тэлефануюць…", "Адказаць", "Адхіліць"],
        "bg": ["Обаждат Ви се…", "Приемане", "Отхвърляне"],
        "bn": ["আপনাকে কল করছে…", "উত্তর দিন", "প্রত্যাখ্যান"],
        "bs": ["Zove vas…", "Odgovori", "Odbij"],
        "ca": ["Us estan trucant…", "Respon", "Rebutja"],
        "cs": ["Volá vám…", "Přijmout", "Odmítnout"],
        "da": ["Ringer til dig…", "Besvar", "Afvis"],
        "de": ["Ruft Sie an…", "Annehmen", "Ablehnen"],
        "el": ["Σας καλεί…", "Απάντηση", "Απόρριψη"],
        "en": ["Calling You…", "Answer", "Decline"],
        "es": ["Le están llamando…", "Responder", "Rechazar"],
        "et": ["Teile helistatakse…", "Vasta", "Keeldu"],
        "fa": ["در حال تماس با شما…", "پاسخ", "رد"],
        "fi": ["Soittaa sinulle…", "Vastaa", "Hylkää"],
        "fr": ["Vous appelle…", "Répondre", "Refuser"],
        "ga": ["Ag glaoch ort…", "Freagair", "Diúltaigh"],
        "gu": ["તમને કૉલ આવી રહ્યો છે…", "જવાબ આપો", "નકારો"],
        "he": ["מתקשרים אליך…", "מענה", "דחייה"],
        "hi": ["आपको कॉल आ रही है…", "कॉल उठाएँ", "अस्वीकार करें"],
        "hr": ["Zove vas…", "Odgovori", "Odbij"],
        "hu": ["Önt hívják…", "Fogadás", "Elutasítás"],
        "hy": ["Զանգում են Ձեզ…", "Պատասխանել", "Մերժել"],
        "id": ["Memanggil Anda…", "Jawab", "Tolak"],
        "is": ["Hringir í þig…", "Svara", "Hafna"],
        "it": ["Chiamata in arrivo…", "Rispondi", "Rifiuta"],
        "ja": ["着信中…", "応答", "拒否"],
        "ka": ["გირეკავთ…", "პასუხი", "უარყოფა"],
        "kk": ["Сізге қоңырау шалуда…", "Жауап беру", "Қабылдамау"],
        "km": ["កំពុងហៅមកលោកអ្នក…", "ឆ្លើយ", "បដិសេធ"],
        "kn": ["ನಿಮಗೆ ಕರೆ ಮಾಡುತ್ತಿದ್ದಾರೆ…", "ಉತ್ತರಿಸಿ", "ತಿರಸ್ಕರಿಸಿ"],
        "ko": ["전화 수신 중…", "받기", "거절"],
        "lt": ["Jums skambina…", "Atsiliepti", "Atmesti"],
        "lv": ["Jums zvana…", "Atbildēt", "Noraidīt"],
        "mk": ["Ве повикува…", "Одговори", "Одбиј"],
        "ml": ["നിങ്ങളെ വിളിക്കുന്നു…", "സ്വീകരിക്കുക", "നിരസിക്കുക"],
        "mn": ["Танд залгаж байна…", "Хариулах", "Татгалзах"],
        "mr": ["तुम्हाला कॉल करत आहे…", "उत्तर द्या", "नाकारा"],
        "ms": ["Memanggil Anda…", "Jawab", "Tolak"],
        "my": ["သင့်ကို ခေါ်ဆိုနေသည်…", "ဖြေရန်", "ငြင်းရန်"],
        "ne": ["तपाईंलाई कल आउँदैछ…", "उठाउनुहोस्", "अस्वीकार गर्नुहोस्"],
        "nl": ["Belt u…", "Opnemen", "Weigeren"],
        "nb": ["Ringer deg…", "Svar", "Avvis"],
        "pa": ["ਤੁਹਾਨੂੰ ਕਾਲ ਆ ਰਹੀ ਹੈ…", "ਜਵਾਬ ਦਿਓ", "ਅਸਵੀਕਾਰ ਕਰੋ"],
        "pl": ["Dzwoni do Ciebie…", "Odbierz", "Odrzuć"],
        "pt": ["Está a ligar-lhe…", "Atender", "Recusar"],
        "ro": ["Vă sună…", "Răspundeți", "Respingeți"],
        "ru": ["Вам звонят…", "Ответить", "Отклонить"],
        "si": ["ඔබව අමතමින්…", "පිළිතුරු දෙන්න", "ප්‍රතික්ෂේප කරන්න"],
        "sk": ["Volá vám…", "Prijať", "Odmietnuť"],
        "sl": ["Kliče vas…", "Sprejmi", "Zavrni"],
        "sq": ["Po ju telefonon…", "Përgjigju", "Refuzo"],
        "sr": ["Позива вас…", "Јави се", "Одбиј"],
        "sv": ["Ringer dig…", "Svara", "Avvisa"],
        "sw": ["Anakupigia…", "Pokea", "Kataa"],
        "ta": ["உங்களை அழைக்கிறார்…", "பதிலளி", "நிராகரி"],
        "te": ["మీకు కాల్ చేస్తున్నారు…", "జవాబివ్వండి", "తిరస్కరించండి"],
        "th": ["สายเรียกเข้า…", "รับสาย", "ปฏิเสธ"],
        "tr": ["Sizi Arıyor…", "Cevapla", "Reddet"],
        "uk": ["Вам телефонують…", "Відповісти", "Відхилити"],
        "ur": ["آپ کو کال آ رہی ہے…", "جواب دیں", "مسترد کریں"],
        "uz": ["Sizga qoʻngʻiroq qilinmoqda…", "Javob berish", "Rad etish"],
        "vi": ["Đang gọi cho bạn…", "Trả lời", "Từ chối"],
        "zh": ["来电中…", "接听", "拒绝"],
    ]
}
