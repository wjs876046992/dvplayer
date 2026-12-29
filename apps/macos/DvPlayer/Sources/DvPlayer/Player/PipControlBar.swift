import AppKit

/// 画中画悬浮窗的悬停控件行：切集（左右）+ 快进 / 暂停 / 快退（中央）。
///
/// 图标与手机播放页同一套字形（Lucide 24 网格 path，源见 DvIcon.kt）：
/// 主传输（播放 / 暂停）实心，快退 / 快进环形箭头 + 实心「10」标签
/// （seek 步长 ±10 秒，与主窗键盘 ←/→ 同口径），切集为竖条 + 三角。
/// 双端共享同一组 path 数据，观感一致；不新造风格。
enum PipGlyphs {
    // 环形箭头（rotate-ccw / rotate-cw，Lucide ISC）+ 箭头头部。
    static let rewindArc = "M3 12a9 9 0 1 0 9-9c-2.52 0-4.93 1-6.74 2.74L3 8"
    static let rewindHead = "M3 3v5h5"
    static let forwardArc = "M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8"
    static let forwardHead = "M21 3v5h-5"
    // 「10」数字标签（实心）：「1」+「0」（外椭圆 / 内孔，even-odd 成孔）。
    static let tenOne = "M8.85 9.2H10.35V15.6H8.85ZM7.35 10.9L8.85 9.4V11.2Z"
    static let tenZero =
        "M11.25 12.4a2.7 3.2 0 1 1 5.4 0a2.7 3.2 0 1 1-5.4 0" +
        "M12.55 12.4a1.4 1.9 0 1 0 2.8 0a1.4 1.9 0 1 0-2.8 0"
    // 主传输（实心）。
    static let play =
        "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z"
    static let pauseBars = "M5 3h5v18h-5z M14 3h5v18h-5z"
    // 切集（实心）：竖条 + 三角。上一集靠水平镜像复用。
    static let skipTri =
        "M6.029 4.285A2 2 0 0 0 3 6v12a2 2 0 0 0 3.029 1.715l9.997-5.998a2 2 0 0 0 .003-3.432z"
    static let skipBarRoundRect: (x: CGFloat, y: CGFloat, w: CGFloat, h: CGFloat, r: CGFloat) =
        (20, 4, 2, 16, 1)
    // 恢复到大窗：大窗描边 + 右下实心小窗 + 指向左上的箭头。
    // 与主窗画中画按钮同一「大矩形 + 小矩形」母题（小窗在右下），
    // 箭头表示把画面放回大窗；Windows 浮层用同一组 path 数据。
    static let restoreFrame =
        "M5 4.5h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z"
    static let restoreMini =
        "M13.5 10h4.5a1.5 1.5 0 0 1 1.5 1.5v2.5a1.5 1.5 0 0 1-1.5 1.5h-4.5" +
        "a1.5 1.5 0 0 1-1.5-1.5v-2.5a1.5 1.5 0 0 1 1.5-1.5z"
    static let restoreArrow = "M10.5 10.5L7 7M7 10.5V7h3.5"
}

/// Lucide path 子集解析（M/L/H/V/C/S/A/Z，含小写相对与隐式重复）。
/// 弧命令拍平成折线段采样，避开 NSBezierPath.appendArc 的坐标方向坑；
/// 坐标系按 SVG（y 向下），控件按钮绘制时整体翻转到 AppKit（y 向上）。
enum PipSvg {
    private static let tokenRegex = try! NSRegularExpression(
        pattern: "[A-Za-z]|[-+]?(?:\\d*\\.\\d+|\\d+)(?:[eE][-+]?\\d+)?")

    static func path(_ d: String) -> NSBezierPath {
        let result = NSBezierPath()
        let range = NSRange(d.startIndex..., in: d)
        var cmd: Character = "M"
        var x: CGFloat = 0, y: CGFloat = 0
        var lastCtrl: CGPoint?
        var buf: [CGFloat] = []

        func emit(_ n: [CGFloat]) {
            let rel = cmd.isLowercase
            let c = cmd.uppercased().first!
            switch c {
                case "M":
                    x = rel ? x + n[0] : n[0]
                    y = rel ? y + n[1] : n[1]
                    result.move(to: CGPoint(x: x, y: y))
                    cmd = rel ? "l" : "L" // 后续坐标对按隐式直线
                case "L":
                    x = rel ? x + n[0] : n[0]
                    y = rel ? y + n[1] : n[1]
                    result.line(to: CGPoint(x: x, y: y))
                    lastCtrl = nil
                case "H":
                    x = rel ? x + n[0] : n[0]
                    result.line(to: CGPoint(x: x, y: y))
                    lastCtrl = nil
                case "V":
                    y = rel ? y + n[0] : n[0]
                    result.line(to: CGPoint(x: x, y: y))
                    lastCtrl = nil
                case "C":
                    let c1 = CGPoint(x: rel ? x + n[0] : n[0], y: rel ? y + n[1] : n[1])
                    let c2 = CGPoint(x: rel ? x + n[2] : n[2], y: rel ? y + n[3] : n[3])
                    x = rel ? x + n[4] : n[4]
                    y = rel ? y + n[5] : n[5]
                    result.curve(to: CGPoint(x: x, y: y), controlPoint1: c1, controlPoint2: c2)
                    lastCtrl = c2
                case "S":
                    // 前一三次贝塞尔的控制点镜像；没有就退化成当前点。
                    let ctrl1 = lastCtrl.map { CGPoint(x: 2 * x - $0.x, y: 2 * y - $0.y) }
                        ?? CGPoint(x: x, y: y)
                    let c2 = CGPoint(x: rel ? x + n[0] : n[0], y: rel ? y + n[1] : n[1])
                    x = rel ? x + n[2] : n[2]
                    y = rel ? y + n[3] : n[3]
                    result.curve(to: CGPoint(x: x, y: y), controlPoint1: ctrl1, controlPoint2: c2)
                    lastCtrl = c2
                case "A":
                    flattenArc(n, rel: rel)
                    lastCtrl = nil
                default:
                    break
            }
        }

        func flattenArc(_ n: [CGFloat], rel: Bool) {
            let rx0 = n[0], ry0 = n[1]
            let fA = n[3], fS = n[4]
            let ex = rel ? x + n[5] : n[5]
            let ey = rel ? y + n[6] : n[6]
            if ex == x && ey == y { return }
            var rx = rx0, ry = ry0
            let dx2 = (x - ex) / 2, dy2 = (y - ey) / 2
            let lam = dx2 * dx2 / (rx * rx) + dy2 * dy2 / (ry * ry)
            if lam > 1 {
                let sc = sqrt(lam)
                rx *= sc
                ry *= sc
            }
            let sign = (fA != fS) ? 1.0 : -1.0
            let num = rx * rx * ry * ry - rx * rx * dy2 * dy2 - ry * ry * dx2 * dx2
            let den = rx * rx * dy2 * dy2 + ry * ry * dx2 * dx2
            let coef = sign * sqrt(max(0, num) / den)
            let cx = coef * rx * dy2 / ry + (x + ex) / 2
            let cy = -coef * ry * dx2 / rx + (y + ey) / 2
            let th1 = atan2((y - cy) / ry, (x - cx) / rx)
            var dth = atan2((ey - cy) / ry, (ex - cx) / rx) - th1
            if fS == 1 && dth < 0 { dth += 2 * .pi }
            if fS == 0 && dth > 0 { dth -= 2 * .pi }
            let steps = max(4, Int(ceil(abs(dth) / (.pi / 12))))
            for i in 1...steps {
                let t = th1 + dth * CGFloat(i) / CGFloat(steps)
                result.line(to: CGPoint(x: cx + rx * cos(t), y: cy + ry * sin(t)))
            }
            x = ex
            y = ey
        }

        func arity(of c: Character) -> Int {
            switch c {
                case "M", "L": return 2
                case "H", "V": return 1
                case "C": return 6
                case "S": return 4
                case "A": return 7
                default: return 0
            }
        }

        for m in tokenRegex.matches(in: d, range: range) {
            guard let tr = Range(m.range, in: d) else { continue }
            let tok = String(d[tr])
            if let letter = tok.first, letter.isLetter {
                let arity = arity(of: letter.uppercased().first!)
                if letter == "Z" || letter == "z" {
                    result.close()
                    lastCtrl = nil
                    buf = []
                    continue
                }
                cmd = letter
                buf = []
                // 零参命令立即收尾；其余等参数攒够再发。
                if arity == 0 { continue }
            } else if let v = Double(tok) {
                buf.append(CGFloat(v))
                let arity = arity(of: cmd.uppercased().first!)
                while arity > 0 && buf.count >= arity {
                    emit(Array(buf.prefix(arity)))
                    buf.removeFirst(arity)
                }
            }
        }
        return result
    }
}

/// 悬浮窗悬停控件按钮：圆底 + 白色字形（线性描边 / 实心填充两通道）。
final class PipControlButton: NSView {
    var onTap: (() -> Void)?

    private var strokes: [NSBezierPath] = []
    private var fills: [NSBezierPath] = []
    private var glyphScale: CGFloat = 1
    // 字形参数缓存：init 时按钮还没布局（bounds=0），layout 后要重算变换。
    private var cachedStroke: [String] = []
    private var cachedFill: [String] = []
    private var cachedMirrored = false
    // 上次应用字形时的按钮宽：bounds 变了才重算。
    private var glyphBoundWidth: CGFloat = 0

    /// 设字形：24 网格 SVG path；`mirrored` 水平镜像（下一集复用上一集字形）。
    func setGlyph(stroke: [String], fill: [String], mirrored: Bool = false) {
        cachedStroke = stroke
        cachedFill = fill
        cachedMirrored = mirrored
        applyGlyph()
    }

    /// 暂停态显播放字形、播放态显暂停字形（和主窗 PlayPauseGlyph 同语义）。
    func setPaused(_ paused: Bool) {
        setGlyph(stroke: [], fill: [paused ? PipGlyphs.play : PipGlyphs.pauseBars])
    }

    private func applyGlyph() {
        // 字形占按钮约 60%：四周留白，图标不贴圆底边。
        let w = max(bounds.width, 1)
        glyphBoundWidth = w
        let s = w * 0.6 / 24
        let off = (w - 24 * s) / 2
        glyphScale = s
        func prep(_ list: [String]) -> [NSBezierPath] {
            list.map { raw in
                let p = PipSvg.path(raw)
                // 合成单一矩阵：镜像（x' = 24 - x）→ 翻转（y' = 24 - y，
                // SVG y 向下 → AppKit y 向上）→ 缩放 + 居中平移。
                // x' = ±s·x + (镜像 ? 24s : 0) + off，y' = -s·y + 24s + off。
                let a: CGFloat = cachedMirrored ? -s : s
                let tx: CGFloat = (cachedMirrored ? 24 * s : 0) + off
                let t = AffineTransform(m11: a, m12: 0, m21: 0, m22: -s, tX: tx, tY: 24 * s + off)
                p.transform(using: t)
                return p
            }
        }
        strokes = prep(cachedStroke)
        fills = prep(cachedFill)
        // 「0」外椭圆 + 内孔靠 even-odd 成孔。
        for p in fills {
            p.windingRule = .evenOdd
        }
        needsDisplay = true
    }

    override func layout() {
        super.layout()
        // init 设字形时 bounds 还是 0；布局完成后按真实尺寸重算。
        if glyphBoundWidth != bounds.width {
            applyGlyph()
        }
    }

    override func draw(_ dirtyRect: NSRect) {
        // 布局时机兜底：glyph 还是按旧 bounds 算的就重算。
        if glyphBoundWidth != bounds.width {
            applyGlyph()
        }
        // 圆底：和 pin / close 按钮同透明度（亮画面上托底）。
        NSColor.black.withAlphaComponent(0.45).setFill()
        NSBezierPath(roundedRect: bounds, xRadius: bounds.width / 2, yRadius: bounds.width / 2)
            .fill()

        NSColor.white.setStroke()
        NSColor.white.setFill()
        for p in strokes {
            p.lineWidth = 2 * glyphScale // 线宽 2/24 网格比例，同手机口径
            p.lineCapStyle = .round
            p.lineJoinStyle = .round
            p.stroke()
        }
        for p in fills {
            p.fill()
        }
    }

    override func mouseDown(with event: NSEvent) {
        onTap?()
    }
}