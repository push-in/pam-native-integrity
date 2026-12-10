import DeviceCheck
import Foundation

/// The module's answer to one call, in the wire values of
/// pam-native.idl.json (IntegrityAnswer).
struct IntegrityAnswer: Equatable {
    enum Status: Int64 {
        case done = 1
        case unavailable = 2
        case failed = 3
    }

    /// Plugin reasons, the Integrity::ERROR_* constants in PHP.
    static let otherPlatform = "otherPlatform"
    static let unexpected = "unexpectedError"

    var status: Status
    var value: String?
    var supported: Bool?
    var error: String?
    var code: Int?

    static func done(_ value: String? = nil) -> IntegrityAnswer {
        IntegrityAnswer(status: .done, value: value)
    }

    static func unavailable(_ error: String, code: Int = 0) -> IntegrityAnswer {
        IntegrityAnswer(status: .unavailable, error: error, code: code)
    }

    static func failed(_ error: String, code: Int = 0) -> IntegrityAnswer {
        IntegrityAnswer(status: .failed, error: error, code: code)
    }

    /// App Attest errors keep the name and number of their `DCError.Code`.
    /// `featureUnsupported` (the Simulator, a device without App Attest) is
    /// unavailable; the rest are failures of this call.
    static func failure(_ error: Error?) -> IntegrityAnswer {
        guard let error = error as NSError?, error.domain == DCError.errorDomain else {
            return .failed(unexpected)
        }
        let code = error.code
        switch DCError.Code(rawValue: code) {
        case .featureUnsupported?: return .unavailable("featureUnsupported", code: code)
        case .unknownSystemFailure?: return .failed("unknownSystemFailure", code: code)
        case .invalidInput?: return .failed("invalidInput", code: code)
        case .invalidKey?: return .failed("invalidKey", code: code)
        case .serverUnavailable?: return .failed("serverUnavailable", code: code)
        default: return .failed("DCError.\(code)", code: code)
        }
    }
}
