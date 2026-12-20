<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/banner-dark.svg">
  <img src=".github/assets/banner-light.svg" width="880" alt="pam-native-integrity: app attestation in PHP for PAM Native, from Play Integrity on Android and App Attest on iOS.">
</picture>

**Proof, checked on your server, that a request comes from your genuine app on a genuine device.**<br>
Play Integrity standard requests on Android and App Attest on iOS, from PHP, with typed errors on both.

[![Packagist](https://img.shields.io/packagist/v/pushinbr/pam-native-integrity?label=packagist&color=f53003)](https://packagist.org/packages/pushinbr/pam-native-integrity)
[![Latest release](https://img.shields.io/github/v/release/push-in/pam-native-integrity?label=release&color=e3a008)](https://github.com/push-in/pam-native-integrity/releases/latest)
![PHP 8.5](https://img.shields.io/badge/php-8.5-777bb4)
[![CI](https://img.shields.io/github/actions/workflow/status/push-in/pam-native-integrity/ci.yml?branch=main&label=ci)](https://github.com/push-in/pam-native-integrity/actions/workflows/ci.yml)
[![License](https://img.shields.io/github/license/push-in/pam-native-integrity?color=1f6feb)](LICENSE)

[Install](#install) · [Quick example](#quick-example) · [API](#api) · [Errors](#errors) · [Server verification](#server-verification) · [Limits](#limits) · [Testing](#testing) · [Evaluated packages](#evaluated-packages)

</div>

<a id="install"></a>
## <picture><img src=".github/assets/icons/terminal.svg" width="22" height="22" alt=""></picture> Install

Inside a PAM Native project (core 1.55 or later):

```sh
pam composer require pushinbr/pam-native-integrity
```

Rebuild the app afterwards: the plugin adds the Play Integrity library to the Android build and links Apple's DeviceCheck framework on iOS. New to PAM? `pam init my-app --template native` creates a project (see the [PAM Native overview](https://pamphp.com/native/overview/)).

Before the first token:

- **Android:** a Google Cloud project with the Play Integrity API enabled, linked to the app in the Play Console (**Protected with Play** → **Play Integrity API**). You pass its **project number** to `prepare()` ([setup](https://developer.android.com/google/play/integrity/setup)).
- **iOS:** nothing to configure for development: without the App Attest entitlement, a development build uses Apple's App Attest sandbox, and TestFlight and App Store builds always use production ([App Attest environment](https://developer.apple.com/documentation/bundleresources/entitlements/com.apple.developer.devicecheck.appattest-environment)).

<a id="quick-example"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> Quick example

Every request you protect starts with a one-time challenge (a nonce) from your server and ends with your server checking the answer. The app only carries it.

**Android:**

```php
use Pam\Integrity\Integrity;
use Pam\Integrity\IntegrityError;
use Pam\Integrity\IntegrityException;

// Once per run, well before the first token (for example when the app starts).
Integrity::prepare(cloudProjectNumber: 123456789012)->catch(function (IntegrityException $error): void {
    // No Play Store (IntegrityUnavailable) or a failed prepare: requestToken() will say so too.
});

// For a request worth protecting: bind the token to the exact request.
$body = json_encode(['amount' => 1500, 'nonce' => $nonceFromYourServer]);
Integrity::requestToken(base64_encode(hash('sha256', $body, true)))
    ->then(function (string $token) use ($body): void {
        // Send $body with the token (for example an X-Integrity-Token header).
    })
    ->catch(function (IntegrityException $error): void {
        // $error->reason is Play's error name, such as PLAY_STORE_NOT_FOUND.
        $retryLater = $error instanceof IntegrityError && $error->isRetryable();
    });
```

**iOS:**

```php
// Once per install: a key in the Secure Enclave, attested by Apple.
Integrity::generateKey()->then(
    fn (string $keyId) => Integrity::attestKey($keyId, hash('sha256', $challengeFromYourServer, true))
        ->then(function (string $attestation) use ($keyId): void {
            // Keep $keyId on the device; send $keyId and $attestation to your server.
        }),
);

// For each request worth protecting, sign it with the attested key.
Integrity::generateAssertion($keyId, hash('sha256', $body, true))
    ->then(function (string $assertion) use ($body): void {
        // Send $body with the assertion; your server checks it with the key it kept.
    });
```

Ask `Integrity::isSupported()` first on iOS: it is `false` on the Simulator and on devices without App Attest, and then every App Attest call rejects with `IntegrityUnavailable`.

<a id="api"></a>
## <picture><img src=".github/assets/icons/grid.svg" width="22" height="22" alt=""></picture> API

Every method returns a `Thenable` (it also works as a `useResource()` loader). Arguments that can never work throw `InvalidArgumentException` before any native call.

| Method | Platform | Fulfills with |
| --- | --- | --- |
| `isSupported()` | both | `bool`. iOS: `DCAppAttestService.isSupported`. Android: `true` whenever the plugin is in the build, because whether Google Play can answer is only known by asking. `false` on a native build without this plugin |
| `prepare(int $cloudProjectNumber)` | Android | `null`, once Play's token provider is ready. Call it once per run; Play allows 5 prepares a minute per app instance |
| `requestToken(string $requestHash)` | Android | The Play Integrity token. `$requestHash` is 1 to 500 bytes: a digest of the request with the server's nonce in it, never plain data |
| `generateKey()` | iOS | A new App Attest key ID |
| `attestKey(string $keyId, string $clientDataHash)` | iOS | Apple's attestation object, base64-encoded |
| `generateAssertion(string $keyId, string $clientDataHash)` | iOS | The assertion, base64-encoded |

`$clientDataHash` is the **raw 32-byte** SHA-256 of the data you attest or sign: `hash('sha256', $clientData, true)`. When Play reports that the prepared provider expired (`INTEGRITY_TOKEN_PROVIDER_INVALID`), the plugin prepares again with the same project number and asks once more before reporting a failure.

<a id="errors"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Errors

A call rejects with one of two `IntegrityException` classes. Both carry the platform's error name in `reason` and its number in `getCode()`:

| Class | Meaning | Examples |
| --- | --- | --- |
| `IntegrityUnavailable` | This device or build cannot attest this way; asking again will not change it. Fall back to a flow your server already accepts from a client that does not attest ([no answer is not a pass](#server-verification)) | Android: `PLAY_STORE_NOT_FOUND` (-2), `API_NOT_AVAILABLE` (-1), `PLAY_SERVICES_NOT_FOUND` (-6), and `CANNOT_BIND_TO_SERVICE` (-9) when the Play Store app is not installed or is disabled, which is what Play says on a device without it. iOS: `featureUnsupported` (1) |
| `IntegrityError` | The service failed this call. `isRetryable()` is true for the failures Google and Apple document as transient; retry those with exponential backoff | Android: `NETWORK_ERROR`, `TOO_MANY_REQUESTS`, `CLOUD_PROJECT_NUMBER_IS_INVALID`, `APP_UID_MISMATCH`, `CANNOT_BIND_TO_SERVICE` with the Play Store installed... ([all codes](https://developer.android.com/google/play/integrity/error-codes)). iOS: `serverUnavailable`, `invalidKey` (generate and attest a new key), `invalidInput` |

**Plugin reasons**, also the `Integrity::ERROR_*` constants (code 0):

| `reason` | When |
| --- | --- |
| `unsupported` (`IntegrityUnavailable`) | A native build without this plugin (rebuild after installing it) |
| `otherPlatform` (`IntegrityUnavailable`) | A Play Integrity method on iOS, or an App Attest method on Android |
| `notPrepared` (`IntegrityError`) | `requestToken()` before a `prepare()` that worked in this run of the app |
| `invalidResponse` (`IntegrityError`) | The native module answered outside its contract (PHP and native code from different versions) |
| `unexpectedError` (`IntegrityError`) | The platform failed in a way the plugin does not map |

Error codes Google or Apple add after the SDK the app was built with are never guessed: they arrive as `StandardIntegrityErrorCode.<n>` or `DCError.<n>`, with the number.

<a id="server-verification"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Server verification

**A token, an attestation or an assertion proves nothing until your server checks it.** The device can be compromised; your server is the one that decides. The flow:

1. The server makes a one-time challenge (random, short-lived, stored with the session) and sends it to the app.
2. The app hashes the request with the challenge in it and calls `requestToken()` (Android) or `attestKey()`/`generateAssertion()` (iOS).
3. The app sends the request and the answer to the server.
4. The server verifies the answer, checks that it carries the hash of the request it received and that the challenge is the one it issued and not used before, and only then acts.

- **Android:** decode the token with Google's `decodeIntegrityToken` ([decrypt and verify](https://developer.android.com/google/play/integrity/standard)), using a service account of the linked Cloud project. From PHP, [`google/apiclient`](https://packagist.org/packages/google/apiclient) has the `Playintegrity` service. Compare `requestDetails.requestHash` with your own hash of the request, then read the [verdicts](https://developer.android.com/google/play/integrity/verdicts) (`appIntegrity`, `deviceIntegrity`, `accountDetails`). Google rejects a token decoded many times (replay protection).
- **iOS:** validate the attestation once and keep the key's public key and counter, then validate each assertion against them ([validating apps that connect to your server](https://developer.apple.com/documentation/devicecheck/validating-apps-that-connect-to-your-server)). The packages in [Evaluated packages](#evaluated-packages) can do this in PHP.
- **No answer is not a pass.** The user of the device can make `IntegrityUnavailable` happen (on Android, disabling the Play Store is enough, no root needed). So the flow without attestation must be one your server already accepts from any client that does not attest (smaller limits, a second factor, manual review), never a way around the check.

<a id="limits"></a>
## <picture><img src=".github/assets/icons/grid.svg" width="22" height="22" alt=""></picture> Limits and privacy

- **Play Integrity quota:** 10,000 token calls a day per Cloud project by default (standard prepares and classic requests share it) and 10,000 decodes; [request more](https://developer.android.com/google/play/integrity/setup) in the Play Console once the project is linked.
- **Play prepares:** at most 5 a minute per app instance. Prepare once per run.
- **App Attest:** attest a key once per install, then sign requests with assertions.
- **Privacy:** the plugin logs nothing and sends nothing on its own; tokens go only to the PHP code that asked. Never put personal data in plain text in a `requestHash`: hash it.
- **Nothing runs in the background**, no Android permission is added, and no iOS entitlement is required. The plugin's Android manifest adds one package-visibility query, for the Play Store app (`com.android.vending`), so a device without it is told apart from a transient `CANNOT_BIND_TO_SERVICE`.

<a id="testing"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> Testing

**In your app's PHP tests**, fake the bridge with [`pushinbr/pam-native-testing`](https://github.com/push-in/pam-native-testing):

```php
use Pam\Integrity\Integrity;
use Pam\Native\Modules\NativeModules;
use Pam\Native\Testing\FakeNativeModuleTransport;

$bridge = new FakeNativeModuleTransport();
$bridge->succeed(Integrity::MODULE, 'requestToken', ['status' => 1, 'value' => 'test-token']);
$bridge->succeed(Integrity::MODULE, 'prepare', ['status' => 3, 'error' => 'NETWORK_ERROR', 'code' => -3]);
NativeModules::useTransport($bridge);
// requestToken() now fulfills with 'test-token'; prepare() rejects with a retryable IntegrityError.
```

`status` is 1 (done, with `value` or `supported`), 2 (unavailable) or 3 (failed), with `error` and `code`: the wire contract in [`pam-native.idl.json`](pam-native.idl.json).

**On a device:**

- **Android:** the verdicts describe the app as Google Play knows it, so test with a build Play distributes (an internal testing track), and use the Play Console's [testing tools](https://developer.android.com/google/play/integrity/additional-tools) for chosen verdicts.
- **iOS:** App Attest needs a real device; the Simulator answers `isSupported() === false`.

**This repository's CI** runs the PHP contracts (every success and error path through the fake bridge), PHPStan level 9 and Plugin Kit conformance; compiles, lints and unit-tests the Android module (the Play flow against a scripted `StandardIntegrityManager`, including the prepare-again path); runs the real module and Play library on an API 34 emulator without the Play Store, which must answer with a typed error; runs the App Attest mapping contracts on macOS; compiles the iOS module against the PamNative Swift package; and runs a smoke binary on an iOS Simulator, where App Attest must answer `featureUnsupported`.

<a id="platform-support"></a>
## <picture><img src=".github/assets/icons/grid.svg" width="22" height="22" alt=""></picture> Platform support

| Platform | Support | Notes |
| --- | --- | --- |
| Android | API 26+ | `com.google.android.play:integrity:1.6.0`, standard requests; needs the Google Play Store and Play services |
| iOS | 15.0+ | App Attest (DeviceCheck); real devices only |
| PAM Native | 1.55.0 to < 2.0.0 | From `pam-native.plugin.json`; PHP 8.5+ |

Required PAM Native capabilities: `runtime.modules.v1`, `wire.binary.v1`. Out of scope for 0.1.0: Play Integrity classic requests, Play's remediation dialogs (`showDialog`), Android Key Attestation, Firebase App Check, and verification on the server (see [Server verification](#server-verification)).

<a id="evaluated-packages"></a>
## <picture><img src=".github/assets/icons/book.svg" width="22" height="22" alt=""></picture> Evaluated packages

| Package | Version and date | License | Used? |
| --- | --- | --- | --- |
| [`com.google.android.play:integrity`](https://developer.android.com/google/play/integrity/overview) | 1.6.0, 2025-11-20 (Google Maven, the latest) | Play Integrity API Terms of Service | **Yes**, the official API. It pulls `play-services-basement` 18.9.0, `play-services-tasks` 18.2.0 and Play Core `core-common` 2.0.4; its manifest declares no permission, component or query. Gradle resolves it in the app's build; this repository does not redistribute it. It ships no test fake, so the unit tests script `StandardIntegrityManager`, an interface |
| [App Attest](https://developer.apple.com/documentation/devicecheck/establishing-your-app-s-integrity) (`DCAppAttestService`) | iOS 14.0+ | Apple SDK | **Yes**, Apple's system framework; nothing to download |
| [`@expo/app-integrity`](https://www.npmjs.com/package/@expo/app-integrity) | 58.0.2 (npm, 1.8 M downloads from 2026-11-09 to 2026-12-08) | MIT | No: an Expo module for React Native. Read to compare the API surface (App Attest and Play Integrity standard requests) |
| [`google/apiclient`](https://packagist.org/packages/google/apiclient) | 2.20.2, 2026-12-03 (Packagist, 242 M downloads, Google) | Apache-2.0 | Not a dependency: a server-side option. Its `google/apiclient-services` (0.468.0) has the `Playintegrity` service for `decodeIntegrityToken` |
| [`jewei/app-attest-php`](https://packagist.org/packages/jewei/app-attest-php) | 1.0.1, 2026-11-27 (3.5 k downloads) | MIT | Not a dependency: a server-side option to verify attestations and assertions, needs only `ext-openssl`. Young project with a single maintainer; review it before relying on it |
| [`oire/app-attest`](https://packagist.org/packages/oire/app-attest) | 2.0.0, 2026-10-10 (650 downloads) | Apache-2.0 | Not a dependency: a server-side option, needs `ext-gmp` and `ext-sodium`. Young project; review it before relying on it |

Packagist searches for "app attest", "appattest", "play integrity", "playintegrity" and "devicecheck" found no package that runs on the device: the client side needs the platforms' native APIs, so this plugin is a thin adapter over them.

<a id="docs"></a>
## <picture><img src=".github/assets/icons/book.svg" width="22" height="22" alt=""></picture> Docs

- [Play Integrity standard requests](https://developer.android.com/google/play/integrity/standard)
- [Establishing your app's integrity (App Attest)](https://developer.apple.com/documentation/devicecheck/establishing-your-app-s-integrity)
- [PAM Native overview](https://pamphp.com/native/overview/)
- [Changelog](CHANGELOG.md)
- [Report an issue](https://github.com/push-in/pam-native-integrity/issues)

<a id="pam-ecosystem"></a>
## <picture><img src=".github/assets/icons/plug.svg" width="22" height="22" alt=""></picture> Part of the PAM ecosystem

<p align="center"><picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/pam-wordmark-dark.svg">
  <img src=".github/assets/pam-wordmark-light.svg" height="56" alt="PAM">
</picture></p>

PAM runs PHP natively on servers, desktops and phones. This repository is one piece of it.

| [**PAM**](https://github.com/push-in/pam) | [**PAM Desktop**](https://github.com/push-in/pam-desktop) | [**PAM Native**](https://github.com/push-in/pam-native) | [**Ecosystem**](https://github.com/push-in/pam#ecosystem) |
| --- | --- | --- | --- |
| the runtime and CLI | native desktop apps in PHP | native Android and iOS apps in PHP | every official package and plugin |

<sub>Docs: [pamphp.com](https://pamphp.com/introduction/) · [Issues](https://github.com/push-in/pam-native-integrity/issues)</sub>

<p align="center"><sub><a href="LICENSE">Apache License 2.0</a> · Made in Brazil by Pushin</sub></p>
