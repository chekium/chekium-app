import UIKit
import Capacitor
import WebKit

class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        guard let windowScene = scene as? UIWindowScene else { return }

        window = UIWindow(windowScene: windowScene)
        window?.rootViewController = MainViewController()
        window?.makeKeyAndVisible()

        SceneDelegateProxy.shared.scene(scene, willConnectTo: session, options: connectionOptions)
        // The app was closed when the link was tapped.
        connectionOptions.userActivities.forEach(openLink)
    }

    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        SceneDelegateProxy.shared.scene(scene, openURLContexts: URLContexts)
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        SceneDelegateProxy.shared.scene(scene, continue: userActivity)
        openLink(userActivity)
    }

    /// A chekium.dev link the phone handed to the app (a sign-in link from the e-mail) opens
    /// in the app's own page. Which links the phone hands over is the site's
    /// apple-app-site-association; anything else is left alone.
    private func openLink(_ activity: NSUserActivity) {
        guard activity.activityType == NSUserActivityTypeBrowsingWeb, let link = activity.webpageURL,
              link.scheme == "https", link.host == "chekium.dev" else { return }
        load(link, triesLeft: 20)
    }

    /// On a cold start the page view may not exist yet: wait for it, for two seconds at most.
    private func load(_ link: URL, triesLeft: Int) {
        if let view = (window?.rootViewController as? CAPBridgeViewController)?.webView {
            view.load(URLRequest(url: link))
        } else if triesLeft > 0 {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { [weak self] in self?.load(link, triesLeft: triesLeft - 1) }
        }
    }
}
