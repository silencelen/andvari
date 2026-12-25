import AndvariCore
import AuthenticationServices
import UIKit

/// Start look's AutoFill part. It looks at the mark and says what it sees. It has no passwords and offers none.
final class StartLookAutoFill: ASCredentialProviderViewController {
    /// Whether iOS opened this page because Start look was switched on in Settings.
    private var switchedOn = false

    override func prepareInterfaceForExtensionConfiguration() {
        switchedOn = true
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        let words = UILabel()
        words.numberOfLines = 0
        words.textAlignment = .center
        words.font = .preferredFont(forTextStyle: .body)
        words.text = StartMarkLook.shared.autoFill()
        let close = UIButton(type: .system, primaryAction: UIAction(title: "Close") { [weak self] _ in self?.close() })
        let stack = UIStackView(arrangedSubviews: [words, close])
        stack.axis = .vertical
        stack.spacing = 24
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
        ])
    }

    private func close() {
        if switchedOn {
            extensionContext.completeExtensionConfigurationRequest()
        } else {
            extensionContext.cancelRequest(withError: ASExtensionError(.userCanceled))
        }
    }
}
