import DeviceCheck
import Foundation

// App Attest answers against a scripted service, compiled with
// ios/Sources/IntegrityAnswer.swift and ios/Sources/AppAttestFlow.swift
// (no UIKit or PamNative): macOS in CI, where DeviceCheck is the real one.

var failures = 0
var passed = 0

func expect(_ condition: Bool, _ what: String) {
    if condition {
        passed += 1
    } else {
        failures += 1
        print("FAIL \(what)")
    }
}

func dcError(_ code: DCError.Code) -> Error {
    NSError(domain: DCError.errorDomain, code: code.rawValue)
}

final class ScriptedService: AppAttestService, @unchecked Sendable {
    var isSupported = true
    var keyResult: (String?, Error?) = ("key-1", nil)
    var dataResult: (Data?, Error?) = (Data("attestation".utf8), nil)
    var calls: [String] = []

    func generateKey(completionHandler: @escaping @Sendable (String?, Error?) -> Void) {
        calls.append("generateKey")
        completionHandler(keyResult.0, keyResult.1)
    }

    func attestKey(_ keyId: String, clientDataHash: Data, completionHandler: @escaping @Sendable (Data?, Error?) -> Void) {
        calls.append("attestKey \(keyId) \(clientDataHash.count)")
        completionHandler(dataResult.0, dataResult.1)
    }

    func generateAssertion(_ keyId: String, clientDataHash: Data, completionHandler: @escaping @Sendable (Data?, Error?) -> Void) {
        calls.append("generateAssertion \(keyId) \(clientDataHash.count)")
        completionHandler(dataResult.0, dataResult.1)
    }
}

/// The answers a call delivered; the scripted service answers inline.
final class Received: @unchecked Sendable {
    var answers: [IntegrityAnswer] = []
}

func answers(_ run: (@escaping @Sendable (IntegrityAnswer) -> Void) -> Void) -> [IntegrityAnswer] {
    let received = Received()
    run { received.answers.append($0) }
    return received.answers
}

let hash = Data(repeating: 7, count: 32)

do {
    let service = ScriptedService()
    let flow = AppAttestFlow(service: service)
    expect(flow.isSupported() == IntegrityAnswer(status: .done, supported: true), "isSupported true")
    expect(answers { flow.generateKey($0) } == [.done("key-1")], "a new key ID")
    expect(answers { flow.attestKey("key-1", clientDataHash: hash, $0) } == [.done(Data("attestation".utf8).base64EncodedString())], "attestation in base64")
    expect(answers { flow.generateAssertion("key-1", clientDataHash: hash, $0) } == [.done(Data("attestation".utf8).base64EncodedString())], "assertion in base64")
    expect(service.calls == ["generateKey", "attestKey key-1 32", "generateAssertion key-1 32"], "service calls: \(service.calls)")
}

do {
    // The Simulator: App Attest is never asked.
    let service = ScriptedService()
    service.isSupported = false
    let flow = AppAttestFlow(service: service)
    let unsupported = IntegrityAnswer.unavailable("featureUnsupported", code: 1)
    expect(flow.isSupported() == IntegrityAnswer(status: .done, supported: false), "isSupported false")
    expect(answers { flow.generateKey($0) } == [unsupported], "generateKey unsupported")
    expect(answers { flow.attestKey("k", clientDataHash: hash, $0) } == [unsupported], "attestKey unsupported")
    expect(answers { flow.generateAssertion("k", clientDataHash: hash, $0) } == [unsupported], "generateAssertion unsupported")
    expect(service.calls.isEmpty, "no service call without App Attest")
}

do {
    let service = ScriptedService()
    let flow = AppAttestFlow(service: service)
    let cases: [(DCError.Code, IntegrityAnswer)] = [
        (.unknownSystemFailure, .failed("unknownSystemFailure", code: 0)),
        (.featureUnsupported, .unavailable("featureUnsupported", code: 1)),
        (.invalidInput, .failed("invalidInput", code: 2)),
        (.invalidKey, .failed("invalidKey", code: 3)),
        (.serverUnavailable, .failed("serverUnavailable", code: 4)),
    ]
    for (code, expected) in cases {
        service.dataResult = (nil, dcError(code))
        expect(answers { flow.generateAssertion("k", clientDataHash: hash, $0) } == [expected], "DCError \(code.rawValue)")
    }
    service.dataResult = (nil, NSError(domain: DCError.errorDomain, code: 99))
    expect(answers { flow.attestKey("k", clientDataHash: hash, $0) } == [.failed("DCError.99", code: 99)], "an unknown DCError code")
    service.dataResult = (nil, NSError(domain: NSURLErrorDomain, code: -1009))
    expect(answers { flow.attestKey("k", clientDataHash: hash, $0) } == [.failed(IntegrityAnswer.unexpected)], "another domain")
    service.dataResult = (Data(), nil)
    expect(answers { flow.attestKey("k", clientDataHash: hash, $0) } == [.failed(IntegrityAnswer.unexpected)], "empty data")
    service.keyResult = (nil, nil)
    expect(answers { flow.generateKey($0) } == [.failed(IntegrityAnswer.unexpected)], "no key and no error")
    service.keyResult = (nil, dcError(.serverUnavailable))
    expect(answers { flow.generateKey($0) } == [.failed("serverUnavailable", code: 4)], "generateKey error")
}

print("\(passed) passed, \(failures) failed")
exit(failures == 0 ? 0 : 1)
