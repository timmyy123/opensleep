import StoreKit
import UIKit

/// Another app's App Store page, opened over the current screen: the user can get the app without leaving OpenSleep.
final class AppStorePage: NSObject, SKStoreProductViewControllerDelegate {
    private static let shared = AppStorePage()

    static func show(appID: Int) {
        guard !ProcessInfo.processInfo.isiOSAppOnMac, let screen = topScreen else {
            // On a Mac the page belongs in the App Store app.
            UIApplication.shared.open(URL(string: "https://apps.apple.com/app/id\(appID)")!)
            return
        }
        let page = SKStoreProductViewController()
        page.delegate = shared
        page.loadProduct(withParameters: [SKStoreProductParameterITunesItemIdentifier: appID])
        screen.present(page, animated: true)
    }

    func productViewControllerDidFinish(_ viewController: SKStoreProductViewController) {
        viewController.dismiss(animated: true)
    }

    private static var topScreen: UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        var screen = scenes.first { $0.activationState == .foregroundActive }?.keyWindow?.rootViewController
        while let next = screen?.presentedViewController { screen = next }
        return screen
    }
}
