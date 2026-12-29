import SwiftUI

/// Launch animation, drawn over the app, which is already built underneath. The static launch screen is the plain
/// `LaunchBackground` colour and this view starts from the same empty screen, so the hand-off is invisible. The logo's
/// six Zs open out of the hub while the wheel makes a third of a turn into place, then the splash fades into the app.
struct SplashScreenView: View {
    var onFinished: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var time = 0.0
    @State private var fadedOut = false

    var body: some View {
        SplashArtwork(
            // Reduce Motion: the finished logo, no spin and no zoom.
            time: reduceMotion ? SplashArtwork.spinEnd : time,
            logo: Image("SplashLogo"),
            background: Color("LaunchBackground")
        )
        .ignoresSafeArea()
        .opacity(fadedOut ? 0 : 1)
        .accessibilityHidden(true)
        .task { await run() }
    }

    private func run() async {
        if reduceMotion {
            try? await Task.sleep(for: .seconds(0.4))
            withAnimation(.easeOut(duration: 0.3)) { fadedOut = true }
            try? await Task.sleep(for: .seconds(0.3))
        } else {
            withAnimation(.linear(duration: SplashArtwork.total)) { time = SplashArtwork.total }
            try? await Task.sleep(for: .seconds(SplashArtwork.total))
        }
        onFinished()
    }
}

/// One frame of the launch animation at `time` seconds. Everything is a function of `time`, so a single linear
/// animation of it plays the whole sequence.
struct SplashArtwork: View, Animatable {
    var time: Double
    var logo: Image
    var background: Color

    var animatableData: Double {
        get { time }
        set { time = newValue }
    }

    private static let openEnd = 0.4
    static let spinEnd = 0.5
    static let total = 0.8

    private static let logoSize: CGFloat = 200
    /// The logo's colours, clockwise from the right.
    private static let glow = [
        Color(red: 1.00, green: 0.85, blue: 0.30), Color(red: 1.00, green: 0.55, blue: 0.40),
        Color(red: 1.00, green: 0.42, blue: 0.75), Color(red: 0.85, green: 0.42, blue: 1.00),
        Color(red: 0.36, green: 0.55, blue: 1.00), Color(red: 0.36, green: 0.95, blue: 0.95),
        Color(red: 0.55, green: 0.98, blue: 0.45), Color(red: 1.00, green: 0.85, blue: 0.30),
    ]

    var body: some View {
        let side = Self.logoSize
        let open = Self.easeOut(Self.phase(time, 0, Self.openEnd))
        let spin = Self.easeOut(Self.phase(time, 0, Self.spinEnd))
        // Narrow until the Zs are open, so no neighbour shows through, then wide enough for the glow.
        let reveal = 0.065 + 0.105 * Self.phase(time, Self.openEnd * 0.6, Self.spinEnd)
        let leave = Self.smooth(Self.phase(time, Self.spinEnd, Self.total))

        ZStack {
            background

            ZStack {
                Circle()
                    .fill(AngularGradient(colors: Self.glow, center: .center))
                    .frame(width: side, height: side)
                    .blur(radius: 55)
                    .opacity(0.25 * open)

                logo
                    .resizable()
                    .frame(width: side, height: side)
                    .mask {
                        ZStack {
                            ForEach(LogoZ.all, id: \.self) { z in
                                // The hub is the first fifth of every Z, so the Zs grow from the very first frame.
                                z.trim(from: 0, to: 0.22 + 0.78 * open)
                                    .stroke(style: StrokeStyle(lineWidth: side * reveal, lineCap: .round, lineJoin: .round))
                            }
                        }
                    }
            }
            .rotationEffect(.degrees(-120 * (1 - spin)))
            .scaleEffect(0.6 + 0.4 * open)
            .opacity(Self.phase(time, 0, 0.08))
        }
        .scaleEffect(1 + 0.1 * leave)
        .opacity(1 - leave)
    }

    private static func phase(_ value: Double, _ start: Double, _ end: Double) -> Double {
        min(max((value - start) / (end - start), 0), 1)
    }

    private static func easeOut(_ x: Double) -> Double {
        1 - (1 - x) * (1 - x)
    }

    private static func smooth(_ x: Double) -> Double {
        x * x * (3 - 2 * x)
    }
}

/// Centre line of one of the logo's Zs in the logo's unit square, from its side of the hexagon out to its tip.
private struct LogoZ: Shape, Hashable {
    let points: [CGPoint]

    static let all = [
        LogoZ(0.593, 0.361, 0.440, 0.361, 0.632, 0.130, 0.366, 0.130),
        LogoZ(0.662, 0.504, 0.601, 0.361, 0.862, 0.447, 0.746, 0.232),
        LogoZ(0.568, 0.647, 0.662, 0.504, 0.720, 0.780, 0.857, 0.569),
        LogoZ(0.414, 0.647, 0.568, 0.658, 0.379, 0.867, 0.631, 0.869),
        LogoZ(0.342, 0.502, 0.407, 0.647, 0.137, 0.563, 0.248, 0.778),
        LogoZ(0.429, 0.361, 0.342, 0.497, 0.279, 0.224, 0.133, 0.443),
    ]

    private init(_ xy: CGFloat...) {
        points = stride(from: 0, to: xy.count, by: 2).map { CGPoint(x: xy[$0], y: xy[$0 + 1]) }
    }

    func path(in rect: CGRect) -> Path {
        Path { path in
            path.addLines(points.map { CGPoint(x: rect.minX + $0.x * rect.width, y: rect.minY + $0.y * rect.height) })
        }
    }
}
