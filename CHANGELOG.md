# Changelog

All notable changes to this package are documented here. This project follows
[Semantic Versioning](https://semver.org/).

## Unreleased

### Added

- `Integrity::prepare()` and `Integrity::requestToken()`: Play Integrity
  standard requests on Android (`com.google.android.play:integrity` 1.6.0),
  with one automatic prepare again when Play reports
  `INTEGRITY_TOKEN_PROVIDER_INVALID`.
- `Integrity::generateKey()`, `Integrity::attestKey()` and
  `Integrity::generateAssertion()`: App Attest on iOS 15+, attestations and
  assertions in base64.
- `Integrity::isSupported()`: App Attest's own answer on iOS (false on the
  Simulator), true on Android whenever the plugin is in the build.
- Typed failures: `IntegrityUnavailable` (the device or build cannot attest
  this way) and `IntegrityError` (`isRetryable()` for the failures Google and
  Apple document as transient), both `IntegrityException` with the platform's
  error name in `reason` and its number in `getCode()`.
- Without the Play Store app, Play Integrity answers `CANNOT_BIND_TO_SERVICE`
  rather than `PLAY_STORE_NOT_FOUND`; the plugin then rejects with
  `IntegrityUnavailable`. With the Play Store installed, the same code stays a
  retryable `IntegrityError`. The plugin manifest declares a `<queries>` entry
  for `com.android.vending` so the app can see whether it is installed.
- No Android permission, no iOS entitlement and no background work.
