import DeviceCheck
import Foundation

/// The part of `DCAppAttestService` the plugin calls, so the flow can be
/// tested without the Secure Enclave.
protocol AppAttestService {
    var isSupported: Bool { get }
    func generateKey(completionHandler: @escaping @Sendable (String?, Error?) -> Void)
    func attestKey(_ keyId: String, clientDataHash: Data, completionHandler: @escaping @Sendable (Data?, Error?) -> Void)
    func generateAssertion(_ keyId: String, clientDataHash: Data, completionHandler: @escaping @Sendable (Data?, Error?) -> Void)
}

/// The device's App Attest service.
struct SystemAppAttest: AppAttestService {
    var isSupported: Bool { DCAppAttestService.shared.isSupported }

    func generateKey(completionHandler: @escaping @Sendable (String?, Error?) -> Void) {
        DCAppAttestService.shared.generateKey { keyId, error in completionHandler(keyId, error) }
    }

    func attestKey(_ keyId: String, clientDataHash: Data, completionHandler: @escaping @Sendable (Data?, Error?) -> Void) {
        DCAppAttestService.shared.attestKey(keyId, clientDataHash: clientDataHash) { data, error in completionHandler(data, error) }
    }

    func generateAssertion(_ keyId: String, clientDataHash: Data, completionHandler: @escaping @Sendable (Data?, Error?) -> Void) {
        DCAppAttestService.shared.generateAssertion(keyId, clientDataHash: clientDataHash) { data, error in
            completionHandler(data, error)
        }
    }
}

/// App Attest calls as module answers. Without App Attest (the Simulator,
/// some devices) every call answers `featureUnsupported` without asking the
/// service. Each answer is delivered once.
struct AppAttestFlow {
    let service: AppAttestService

    func isSupported() -> IntegrityAnswer {
        IntegrityAnswer(status: .done, supported: service.isSupported)
    }

    func generateKey(_ onAnswer: @escaping @Sendable (IntegrityAnswer) -> Void) {
        guard service.isSupported else { return onAnswer(Self.unsupported) }
        service.generateKey { keyId, error in
            if let keyId, !keyId.isEmpty, error == nil {
                onAnswer(.done(keyId))
            } else {
                onAnswer(IntegrityAnswer.failure(error))
            }
        }
    }

    func attestKey(_ keyId: String, clientDataHash: Data, _ onAnswer: @escaping @Sendable (IntegrityAnswer) -> Void) {
        guard service.isSupported else { return onAnswer(Self.unsupported) }
        service.attestKey(keyId, clientDataHash: clientDataHash) { data, error in
            onAnswer(Self.base64(data, error))
        }
    }

    func generateAssertion(_ keyId: String, clientDataHash: Data, _ onAnswer: @escaping @Sendable (IntegrityAnswer) -> Void) {
        guard service.isSupported else { return onAnswer(Self.unsupported) }
        service.generateAssertion(keyId, clientDataHash: clientDataHash) { data, error in
            onAnswer(Self.base64(data, error))
        }
    }

    static let unsupported = IntegrityAnswer.unavailable("featureUnsupported", code: DCError.Code.featureUnsupported.rawValue)

    private static func base64(_ data: Data?, _ error: Error?) -> IntegrityAnswer {
        if let data, !data.isEmpty, error == nil {
            return .done(data.base64EncodedString())
        }
        return IntegrityAnswer.failure(error)
    }
}
