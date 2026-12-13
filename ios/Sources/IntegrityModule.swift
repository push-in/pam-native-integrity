import DeviceCheck
import Foundation
import PamNative

/// The `integrity` module behind Integrity:: on iOS: App Attest. Nothing runs
/// until PHP asks, and the answer goes only to the caller. Play Integrity
/// methods answer `otherPlatform`.
public final class IntegrityModule: NativeModule, @unchecked Sendable {
    private let flow = AppAttestFlow(service: SystemAppAttest())

    public init() {}

    public func invoke(method: String, payload: Data, completion: @escaping ModuleCompletion) {
        let values: [String: WireValue]
        do {
            values = try WireMap.decode(payload)
        } catch {
            completion(.failure, Data("Invalid integrity payload".utf8))
            return
        }
        // App Attest calls back on its own queues; answers go out on the main
        // thread, as the core's own modules do.
        let reply = Reply(completion)
        let answer: @Sendable (IntegrityAnswer) -> Void = { answer in
            DispatchQueue.main.async {
                do {
                    reply.completion(.success, try Self.encode(answer))
                } catch {
                    reply.completion(.failure, Data("Cannot encode the integrity answer".utf8))
                }
            }
        }
        switch method {
        case "isSupported":
            answer(flow.isSupported())
        case "generateKey":
            flow.generateKey(answer)
        case "attestKey", "generateAssertion":
            guard case let .text(keyId)? = values["keyId"], !keyId.isEmpty,
                  case let .text(encoded)? = values["clientDataHash"],
                  let hash = Data(base64Encoded: encoded), hash.count == 32
            else {
                completion(.failure, Data("Invalid integrity payload".utf8))
                return
            }
            if method == "attestKey" {
                flow.attestKey(keyId, clientDataHash: hash, answer)
            } else {
                flow.generateAssertion(keyId, clientDataHash: hash, answer)
            }
        case "prepare", "requestToken":
            answer(.unavailable(IntegrityAnswer.otherPlatform))
        default:
            completion(.failure, Data("Unknown integrity method \(method)".utf8))
        }
    }

    private static func encode(_ answer: IntegrityAnswer) throws -> Data {
        var values: [String: WireValue] = ["status": .integer(answer.status.rawValue)]
        if let value = answer.value { values["value"] = .text(value) }
        if let supported = answer.supported { values["supported"] = .flag(supported) }
        if let error = answer.error { values["error"] = .text(error) }
        if let code = answer.code { values["code"] = .integer(Int64(code)) }
        return try WireMap.encode(values)
    }
}

/// The core's completion, called once and only on the main thread.
private final class Reply: @unchecked Sendable {
    let completion: ModuleCompletion

    init(_ completion: @escaping ModuleCompletion) {
        self.completion = completion
    }
}
