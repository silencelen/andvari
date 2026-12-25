import AndvariCore
import SafariServices

/// Start look's Safari part. A small page of its own asks it, from Safari's page menu. It looks at the mark and says what it
/// sees. It never sees a web page.
final class StartLookSafari: NSObject, NSExtensionRequestHandling {
    func beginRequest(with context: NSExtensionContext) {
        let answer = NSExtensionItem()
        answer.userInfo = [SFExtensionMessageKey: ["words": StartMarkLook.shared.safari()]]
        context.completeRequest(returningItems: [answer])
    }
}
