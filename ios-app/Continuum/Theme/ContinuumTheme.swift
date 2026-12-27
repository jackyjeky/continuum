import SwiftUI

public enum ContinuumTheme {
    public static let systemBlue = Color(UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 10/255, green: 132/255, blue: 255/255, alpha: 1) // #0A84FF
            : UIColor(red: 0/255, green: 122/255, blue: 255/255, alpha: 1)   // #007AFF
    })

    public static let systemGreen = Color(UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 48/255, green: 209/255, blue: 88/255, alpha: 1)  // #30D158
            : UIColor(red: 52/255, green: 199/255, blue: 89/255, alpha: 1)  // #34C759
    })

    public static let background = Color(UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor.black                                                  // #000000
            : UIColor(red: 245/255, green: 245/255, blue: 247/255, alpha: 1) // #F5F5F7
    })

    public static let card = Color(UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 44/255, green: 44/255, blue: 46/255, alpha: 1)   // #2C2C2E
            : UIColor.white                                                  // #FFFFFF
    })

    public static let hairline = Color.primary.opacity(0.09)
}

public struct ContinuumCardModifier: ViewModifier {
    var cornerRadius: CGFloat = 22

    public func body(content: Content) -> some View {
        content
            .background(ContinuumTheme.card)
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(ContinuumTheme.hairline, lineWidth: 0.5)
            )
    }
}

public extension View {
    func continuumCard(cornerRadius: CGFloat = 22) -> some View {
        modifier(ContinuumCardModifier(cornerRadius: cornerRadius))
    }
}
