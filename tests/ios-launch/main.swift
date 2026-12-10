import Foundation

// Runs in the iOS Simulator against the real DCAppAttestService, which has no
// App Attest there: isSupported must be false and every call must answer
// featureUnsupported, without reaching Apple. Prints one line for CI.

final class Received: @unchecked Sendable {
    var answers: [IntegrityAnswer] = []
}

let flow = AppAttestFlow(service: SystemAppAttest())
let received = Received()
let done = DispatchSemaphore(value: 0)
let hash = Data(repeating: 1, count: 32)
let record: @Sendable (IntegrityAnswer) -> Void = { answer in
    received.answers.append(answer)
    done.signal()
}
flow.generateKey(record)
flow.attestKey("key", clientDataHash: hash, record)
flow.generateAssertion("key", clientDataHash: hash, record)
for _ in 0..<3 where done.wait(timeout: .now() + 10) == .timedOut {
    print("timeout")
    exit(1)
}
let supported = flow.isSupported().supported == true
let reasons = Set(received.answers.map { "\($0.status):\($0.error ?? "-")" })
print("supported=\(supported) answers=\(reasons.sorted().joined(separator: ","))")
exit(!supported && reasons == ["unavailable:featureUnsupported"] ? 0 : 1)
