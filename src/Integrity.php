<?php

declare(strict_types=1);

namespace Pam\Integrity;

use Closure;
use InvalidArgumentException;
use Pam\Native\Async\Promise;
use Pam\Native\Async\PromiseState;
use Pam\Native\Async\Thenable;
use Pam\Native\Modules\NativeModuleException;
use Pam\Native\Modules\NativeModuleResult;
use Pam\Native\Modules\NativeModules;

/**
 * App attestation: Play Integrity standard requests on Android, App Attest on
 * iOS. Every method returns a Thenable that fulfills with the platform's
 * answer or rejects with an IntegrityUnavailable or an IntegrityError.
 *
 * A token, an attestation or an assertion proves nothing on the device: send
 * it to your server and verify it there, against a challenge the server made.
 */
final class Integrity
{
    /** Native module name shared by the Android and iOS implementations. */
    public const string MODULE = 'integrity';

    /** Play Integrity rejects a longer requestHash (REQUEST_HASH_TOO_LONG). */
    public const int MAX_REQUEST_HASH_LENGTH = 500;

    /** A native host built without this plugin, or one that does not know the method. */
    public const string ERROR_UNSUPPORTED = 'unsupported';

    /** A Play Integrity method called on iOS, or an App Attest method on Android. */
    public const string ERROR_OTHER_PLATFORM = 'otherPlatform';

    /** requestToken() before a prepare() that worked, in this run of the app. */
    public const string ERROR_NOT_PREPARED = 'notPrepared';

    /** The native module answered outside its contract. */
    public const string ERROR_INVALID_RESPONSE = 'invalidResponse';

    /** The platform failed in a way the native module does not map. */
    public const string ERROR_UNEXPECTED = 'unexpectedError';

    private function __construct()
    {
    }

    /**
     * Whether this device has the attestation API at all. On iOS this is
     * App Attest's own answer (false on the Simulator). On Android it is true
     * whenever the plugin is in the build: whether Google Play can answer is
     * only known by asking, and prepare() or requestToken() then rejects with
     * an IntegrityUnavailable (PLAY_STORE_NOT_FOUND, API_NOT_AVAILABLE, or
     * CANNOT_BIND_TO_SERVICE on a device without the Play Store app).
     *
     * @return Thenable fulfills with a bool; false as well for a native host
     *                  without this plugin
     */
    public static function isSupported(): Thenable
    {
        $promise = new Promise();
        NativeModules::call(
            self::MODULE,
            'isSupported',
            [],
            static function (NativeModuleResult $result) use ($promise): void {
                try {
                    $values = $result->values();
                    $supported = $values['supported'] ?? null;
                    if (self::status($values) !== IntegrityStatus::Done || !is_bool($supported)) {
                        throw new InvalidArgumentException('isSupported answers Done with a boolean.');
                    }
                    self::settle($promise, $supported);
                } catch (InvalidArgumentException) {
                    self::fail($promise, new IntegrityError(self::ERROR_INVALID_RESPONSE));
                }
            },
            static function (NativeModuleException $failure) use ($promise): void {
                self::settle($promise, false);
            },
        );

        return $promise;
    }

    /**
     * Android: warms up Play Integrity for requestToken(), once per run of the
     * app and well before you need a token (it can take a few seconds). The
     * plugin prepares again by itself when Play reports that the prepared
     * provider expired (INTEGRITY_TOKEN_PROVIDER_INVALID).
     *
     * @param int $cloudProjectNumber the Google Cloud project number linked to the app in
     *                                the Play Console (App integrity), not the project ID
     * @return Thenable fulfills with null
     */
    public static function prepare(int $cloudProjectNumber): Thenable
    {
        if ($cloudProjectNumber <= 0) {
            throw new InvalidArgumentException('The Google Cloud project number is a positive integer.');
        }

        return self::call('prepare', ['cloudProjectNumber' => $cloudProjectNumber], static fn (): null => null);
    }

    /**
     * Android: a Play Integrity token bound to $requestHash. Your server
     * decodes it with Google's decodeIntegrityToken and checks that its
     * requestDetails.requestHash is the hash it expects for this request.
     *
     * @param string $requestHash a digest of the request you are protecting, with the
     *                            server's nonce in it, at most 500 characters: for
     *                            example base64_encode(hash('sha256', $request, true))
     * @return Thenable fulfills with the token (a string)
     */
    public static function requestToken(string $requestHash): Thenable
    {
        if ($requestHash === '' || strlen($requestHash) > self::MAX_REQUEST_HASH_LENGTH) {
            throw new InvalidArgumentException('A request hash has 1 to '.self::MAX_REQUEST_HASH_LENGTH.' characters.');
        }

        return self::call('requestToken', ['requestHash' => $requestHash], self::text(...));
    }

    /**
     * iOS: a new App Attest key in the Secure Enclave. Keep the key ID (for
     * example in the Keychain or your app's storage) and attest it once with
     * attestKey(); then sign requests with generateAssertion().
     *
     * @return Thenable fulfills with the key ID (a string)
     */
    public static function generateKey(): Thenable
    {
        return self::call('generateKey', [], self::text(...));
    }

    /**
     * iOS: Apple's attestation of the key, for your server to verify once
     * and keep the key's public key.
     *
     * @param string $clientDataHash the raw 32-byte SHA-256 of the data you attest, with the
     *                               server's one-time challenge in it:
     *                               hash('sha256', $clientData, true)
     * @return Thenable fulfills with the attestation object, base64-encoded
     */
    public static function attestKey(string $keyId, string $clientDataHash): Thenable
    {
        return self::call('attestKey', self::keyPayload($keyId, $clientDataHash), self::base64(...));
    }

    /**
     * iOS: an assertion of an attested key over a request, for your server
     * to verify with the key's public key and counter.
     *
     * @param string $clientDataHash the raw 32-byte SHA-256 of the request data:
     *                               hash('sha256', $clientData, true)
     * @return Thenable fulfills with the assertion, base64-encoded
     */
    public static function generateAssertion(string $keyId, string $clientDataHash): Thenable
    {
        return self::call('generateAssertion', self::keyPayload($keyId, $clientDataHash), self::base64(...));
    }

    /** @return array<string, string> */
    private static function keyPayload(string $keyId, string $clientDataHash): array
    {
        if ($keyId === '' || strlen($keyId) > 256) {
            throw new InvalidArgumentException('Pass the key ID generateKey() gave.');
        }
        if (strlen($clientDataHash) !== 32) {
            throw new InvalidArgumentException(
                "The client data hash is the raw 32-byte SHA-256 digest: hash('sha256', \$clientData, true).",
            );
        }

        return ['keyId' => $keyId, 'clientDataHash' => base64_encode($clientDataHash)];
    }

    /**
     * @param array<string, string|int|float|bool> $payload
     * @param Closure(mixed): mixed $accept the fulfilled value from the answer's `value`;
     *                                      throws InvalidArgumentException outside the contract
     */
    private static function call(string $method, array $payload, Closure $accept): Thenable
    {
        $promise = new Promise();
        NativeModules::call(
            self::MODULE,
            $method,
            $payload,
            static function (NativeModuleResult $result) use ($promise, $accept): void {
                try {
                    $values = $result->values();
                    $status = self::status($values);
                    if ($status === IntegrityStatus::Done) {
                        self::settle($promise, $accept($values['value'] ?? null));

                        return;
                    }
                    $reason = $values['error'] ?? null;
                    $code = $values['code'] ?? 0;
                    if (!is_string($reason) || !is_int($code)) {
                        throw new InvalidArgumentException('A failed answer has an error name and an integer code.');
                    }
                    self::fail($promise, $status === IntegrityStatus::Unavailable
                        ? new IntegrityUnavailable($reason, $code)
                        : new IntegrityError($reason, $code));
                } catch (InvalidArgumentException) {
                    self::fail($promise, new IntegrityError(self::ERROR_INVALID_RESPONSE));
                }
            },
            static function (NativeModuleException $failure) use ($promise): void {
                self::fail($promise, new IntegrityUnavailable(self::ERROR_UNSUPPORTED, message: $failure->getMessage()));
            },
        );

        return $promise;
    }

    /** @param array<string, string|int|float|bool> $values */
    private static function status(array $values): IntegrityStatus
    {
        $status = $values['status'] ?? null;

        return (is_int($status) ? IntegrityStatus::tryFrom($status) : null)
            ?? throw new InvalidArgumentException('Unknown integrity answer status.');
    }

    private static function text(mixed $value): string
    {
        return is_string($value) && $value !== '' ? $value : throw new InvalidArgumentException('The answer has no value.');
    }

    private static function base64(mixed $value): string
    {
        $text = self::text($value);
        if (base64_decode($text, true) === false) {
            throw new InvalidArgumentException('The answer is not base64.');
        }

        return $text;
    }

    private static function settle(Promise $promise, mixed $value): void
    {
        if ($promise->state() === PromiseState::Pending) {
            $promise->resolve($value);
        }
    }

    private static function fail(Promise $promise, IntegrityException $error): void
    {
        if ($promise->state() === PromiseState::Pending) {
            $promise->reject($error);
        }
    }
}
