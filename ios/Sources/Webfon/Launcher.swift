import UIKit

/// The widget's launcher (App.vue, `cd-toggle`) drawn natively over the app: a live call or chat whose widget the visitor
/// closed, its page running on. It comes up over the widget's own, the cross turning into the chat icon while the widget
/// shrinks into it, then moves clear of the app's tab bar; opening goes the other way. Its own window keeps it over
/// whatever the app presents meanwhile; no larger than the button, it leaves the touches beside it and the status bar to
/// the app.
@MainActor
final class Launcher: NSObject {
    private let window: UIWindow
    private let host: UIWindow
    private let position: String
    private let button: UIButton
    private let back = UIView(frame: side)
    private let chat = UIView(frame: side)
    private let cross = UIView(frame: side)
    private let badge = UILabel()
    private static let side = CGRect(x: 0, y: 0, width: 52, height: 52)
    private var layout: Layout?
    /// Over the widget's own, not at rest.
    private var docked: Bool
    /// Where the visitor dragged it: it comes back there while the app runs.
    private static var dropped: CGPoint?
    private var grip = CGPoint.zero

    /// The widget's unread messages, as its own badge.
    var count = 0 {
        didSet {
            badge.text = "\(count)"
            badge.isHidden = count == 0
            badge.superview?.accessibilityValue = badge.text
            let width = max(21, badge.intrinsicContentSize.width + 12)
            badge.frame = CGRect(x: 56 - width, y: -4, width: width, height: 21)
        }
    }

    /// It steps aside for an agent's ring card, as the widget's own does.
    var isHidden: Bool {
        get { window.isHidden }
        set { window.isHidden = newValue }
    }

    /// Not `docked`: no widget shrinks into it, it comes up at rest.
    init(over host: UIWindow, position: String, color: UIColor, docked: Bool = true, onTap: @escaping () -> Void) {
        self.host = host
        self.position = position
        self.docked = docked
        window = host.windowScene.map(LauncherWindow.init(windowScene:)) ?? LauncherWindow(frame: .zero)
        window.windowLevel = .normal + 1
        button = UIButton(frame: Self.side, primaryAction: UIAction { _ in onTap() })
        super.init()
        draw(color)
        button.addGestureRecognizer(UIPanGestureRecognizer(target: self, action: #selector(drag)))
        let controller = UIViewController()
        window.rootViewController = controller
        window.frame.size = Self.side.size
        window.center = docked ? spot : rest
        window.alpha = docked ? 1 : 0
        controller.view.addSubview(button)
        window.isUserInteractionEnabled = !docked
        window.isHidden = false
        turn(open: docked)
        UIView.animate(withDuration: 0.25) {
            self.window.alpha = 1
            self.turn(open: false)
        }
        // The app's window turned or was resized: placed again, once iOS has turned this one too.
        let layout = Layout(frame: host.bounds)
        layout.onChange = { [weak self] in DispatchQueue.main.async { self.map { $0.window.center = $0.docked ? $0.spot : $0.rest } } }
        host.addSubview(layout)
        self.layout = layout
    }

    /// The widget is gone: clear of the app's bar, and it takes touches.
    func settle() {
        docked = false
        window.isUserInteractionEnabled = true
        UIView.animate(withDuration: 0.3, delay: 0.1, options: [.curveEaseInOut, .allowUserInteraction]) { self.window.center = self.rest }
    }

    /// Back over the widget's own, which then grows out of it (`done`).
    func leave(_ done: @escaping () -> Void) {
        docked = true
        count = 0
        isHidden = false
        window.isUserInteractionEnabled = false
        UIView.animate(withDuration: window.center == spot ? 0 : 0.2, animations: { self.window.center = self.spot }, completion: { _ in
            done()
            UIView.animate(withDuration: 0.25) { self.turn(open: true) }
        })
    }

    func dismiss() {
        layout?.removeFromSuperview()
        window.isUserInteractionEnabled = false
        UIView.animate(withDuration: 0.2, animations: { self.window.alpha = 0 }, completion: { [window] _ in
            window.isHidden = true
            window.windowScene = nil   // the scene keeps a hidden window otherwise
        })
    }

    @objc private func drag(_ pan: UIPanGestureRecognizer) {
        let touch = pan.location(in: host)
        if pan.state == .began { grip = CGPoint(x: window.center.x - touch.x, y: window.center.y - touch.y) }
        Self.dropped = CGPoint(x: touch.x + grip.x, y: touch.y + grip.y)
        window.center = rest
    }

    // MARK: Place

    /// The middle of the widget's own launcher (App.vue, `cd-app`): 52 px, 12 from the sides and the top or bottom edge, or
    /// at the safe area's.
    static func spot(in host: UIView, _ position: String) -> CGPoint {
        let area = host.bounds, safe = host.safeAreaInsets
        return CGPoint(x: position.hasSuffix("left") ? safe.left + 38 : area.maxX - safe.right - 38,
                       y: position.hasPrefix("top") ? max(12, safe.top) + 26 : area.maxY - max(12, safe.bottom) - 26)
    }

    private var spot: CGPoint { Self.spot(in: host, position) }

    /// Where the visitor dragged it, inside the screen; else the same spot, clear of the app's own bar there: above its tab
    /// bar, below its navigation bar.
    private var rest: CGPoint {
        if let dropped = Self.dropped {
            let area = host.bounds.inset(by: host.safeAreaInsets).insetBy(dx: 34, dy: 34)
            return CGPoint(x: min(max(dropped.x, area.minX), area.maxX), y: min(max(dropped.y, area.minY), area.maxY))
        }
        var point = spot
        let top = position.hasPrefix("top")
        guard let bar = Self.find(top ? UINavigationBar.self : UITabBar.self, in: host) else { return point }
        let frame = bar.convert(bar.bounds, to: host)
        if frame.intersects(CGRect(x: point.x - 26, y: point.y - 26, width: 52, height: 52)) { point.y = top ? frame.maxY + 34 : frame.minY - 34 }
        return point
    }

    private static func find(_ type: UIView.Type, in view: UIView) -> UIView? {
        guard !view.isHidden, view.alpha > 0 else { return nil }
        if view.isKind(of: type) { return view }
        for child in view.subviews.reversed() { if let found = find(type, in: child) { return found } }
        return nil
    }

    // MARK: Views

    /// The close cross of an open widget or the chat icon of a closed one, turning into each other as on the web.
    private func turn(open: Bool) {
        back.transform = open ? CGAffineTransform(scaleX: 0.9, y: 0.9) : .identity
        chat.alpha = open ? 0 : 1
        chat.transform = open ? CGAffineTransform(rotationAngle: .pi / 2).scaledBy(x: 0.5, y: 0.5) : .identity
        cross.alpha = open ? 1 : 0
        cross.transform = open ? .identity : CGAffineTransform(rotationAngle: -.pi / 2).scaledBy(x: 0.4, y: 0.4)
    }

    private func draw(_ color: UIColor) {
        button.accessibilityLabel = "Webfon"
        button.layer.shadowOpacity = 0.22
        button.layer.shadowRadius = 2.5
        button.layer.shadowOffset = CGSize(width: 0, height: 1)
        back.layer.addSublayer(Self.layer(Shape.back, fill: color))
        chat.layer.addSublayer(Self.layer(Shape.phone, fill: .white, scale: 0.85))
        chat.layer.addSublayer(Self.wave(Shape.near, begin: 0.2, dash: 6))
        chat.layer.addSublayer(Self.wave(Shape.far, begin: 0.5, dash: 8))
        let lines = Self.layer(Shape.cross, line: 1.2)
        lines.lineCap = .round
        cross.layer.addSublayer(lines)
        badge.backgroundColor = UIColor(red: 0xef / 255, green: 0x44 / 255, blue: 0x44 / 255, alpha: 1)
        badge.textColor = .white
        badge.font = .systemFont(ofSize: 12, weight: .semibold)
        badge.textAlignment = .center
        badge.layer.cornerRadius = 10.5
        badge.clipsToBounds = true
        badge.isHidden = true
        for part in [back, chat, cross] {
            part.isUserInteractionEnabled = false
            button.addSubview(part)
        }
        button.addSubview(badge)
    }

    /// A path of the SVG, filled or a white line, from its 24 units to the button's 52 pt.
    private static func layer(_ shape: String, fill: UIColor? = nil, line: CGFloat = 0, scale: CGFloat = 1) -> CAShapeLayer {
        let layer = CAShapeLayer()
        layer.path = Shape.path(shape)
        layer.setAffineTransform(CGAffineTransform(translationX: 26, y: 26).scaledBy(x: scale * 52 / 24, y: scale * 52 / 24).translatedBy(x: -12, y: -12))
        layer.fillColor = fill?.cgColor
        layer.strokeColor = line > 0 ? UIColor.white.cgColor : nil
        layer.lineWidth = line
        return layer
    }

    /// An arc beside the handset, drawn and wiped from its middle: the SVG's own dash animation.
    private static func wave(_ shape: String, begin: Double, dash: Double) -> CALayer {
        let layer = layer(shape, line: 1.3, scale: 0.85)
        guard !UIAccessibility.isReduceMotionEnabled else { return layer }
        layer.lineDashPattern = [dash as NSNumber, dash as NSNumber]
        layer.lineDashPhase = dash
        let wave = CAKeyframeAnimation(keyPath: "lineDashPhase")
        wave.values = [dash, 0, dash, dash]
        wave.keyTimes = [0, 0.3, 0.6, 1]
        wave.duration = 2.7
        wave.beginTime = CACurrentMediaTime() + begin
        wave.repeatCount = .infinity
        wave.isRemovedOnCompletion = false   // it goes on when the app comes back
        layer.add(wave, forKey: nil)
        return layer
    }
}

/// The launcher's drawing: the paths of App.vue's SVG, in its 24 units. In code, not image files: no file for an app's build
/// to miss.
private enum Shape {
    static let back = """
        M12.001,0C9.212,0 6.859,2.228 6.621,5.094C6.221,4.998 5.812,4.949 5.401,4.949\
        C5.401,4.949 5.4,4.949 5.4,4.949C2.438,4.949 0,7.463 0,10.518C0,12.735 1.284,14.749 3.258,15.629\
        C2.775,16.481 2.521,17.45 2.521,18.437C2.522,21.491 4.959,24.004 7.921,24.004\
        C9.518,24.004 11.036,23.273 12.061,22.011C13.086,23.272 14.603,24.001 16.199,24.001\
        C19.161,24.001 21.599,21.488 21.599,18.433C21.599,17.469 21.356,16.521 20.894,15.683\
        C22.789,14.768 24.004,12.796 24.004,10.639C24.004,7.585 21.567,5.071 18.604,5.071\
        C18.195,5.071 17.788,5.12 17.389,5.214C17.209,2.299 14.834,0.001 12.001,0Z
        """
    static let phone = """
        M8.811,16.277C10.693,17.927 12.934,19.148 14.687,19.033C15.476,18.981 16.148,18.66 16.664,18.013\
        C16.964,17.631 17.138,17.196 17.111,16.781C17.091,16.475 16.955,16.189 16.649,16.001L14.691,14.792\
        C14.391,14.615 14.146,14.533 13.926,14.547C13.645,14.566 13.411,14.741 13.148,15.034L12.742,15.49\
        C12.685,15.557 12.604,15.597 12.517,15.604C12.419,15.61 12.331,15.579 12.262,15.553\
        C11.876,15.376 11.191,14.862 10.547,14.303C9.909,13.744 9.31,13.133 9.09,12.767\
        C9.042,12.695 9.014,12.612 9.007,12.526C9.001,12.447 9.02,12.366 9.083,12.294L9.481,11.82\
        C9.738,11.521 9.881,11.266 9.863,10.985C9.848,10.765 9.735,10.533 9.514,10.259L8.078,8.494\
        C7.845,8.215 7.538,8.106 7.208,8.128C6.804,8.154 6.395,8.365 6.063,8.737\
        C5.508,9.345 5.291,10.064 5.342,10.84C5.458,12.594 6.936,14.633 8.811,16.277
        """
    static let near = """
        M13.978,10.692C13.555,10.314 13.058,10.013 12.518,9.801M13.978,10.692\
        C14.392,11.055 14.748,11.502 15.019,11.993
        """
    static let far = "M15.35,9.116C14.506,8.375 13.469,7.862 12.332,7.642M15.35,9.116C16.187,9.857 16.831,10.81 17.19,11.901"
    static let cross = "M9.57,10.57L14.43,15.43M14.43,10.57L9.57,15.43"

    /// Absolute M, L, C and Z commands, one point or three each: all that these use.
    static func path(_ d: String) -> CGPath {
        let path = CGMutablePath()
        for command in d.replacingOccurrences(of: "([MLCZ])", with: "|$1", options: .regularExpression).split(separator: "|") {
            let numbers = command.dropFirst().split { $0 == "," || $0 == " " }.compactMap { Double($0) }
            let points = stride(from: 0, to: numbers.count - 1, by: 2).map { CGPoint(x: numbers[$0], y: numbers[$0 + 1]) }
            switch command.first {
            case "M": path.move(to: points[0])
            case "L": path.addLine(to: points[0])
            case "C": path.addCurve(to: points[2], control1: points[0], control2: points[1])
            default: path.closeSubpath()
            }
        }
        return path
    }
}

private final class LauncherWindow: UIWindow {
    /// A touch makes its window the key one: the app's field would lose the keyboard, and the widget would open in this one.
    override var canBecomeKey: Bool { false }
}

/// Follows the app's window, unseen, and tells when its size changed.
private final class Layout: UIView {
    var onChange: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isHidden = true
        autoresizingMask = [.flexibleWidth, .flexibleHeight]
    }

    required init?(coder: NSCoder) { nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        onChange?()
    }
}
