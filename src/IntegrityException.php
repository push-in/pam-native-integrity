<?php

declare(strict_types=1);

namespace Pam\Integrity;

use InvalidArgumentException;
use RuntimeException;

/**
 * Why an attestation call did not give a token, a key or an attestation.
 * The reason is the platform's own name for it (Play Integrity's
 * `StandardIntegrityErrorCode`, App Attest's `DCError.Code`) or one of the
 * `Integrity::ERROR_*` reasons of the plugin; getCode() is the platform's
 * number for it (0 for a plugin reason).
 */
abstract class IntegrityException extends RuntimeException
{
    final public function __construct(public readonly string $reason, int $code = 0, string $message = '')
    {
        if (preg_match('/^[A-Za-z][A-Za-z0-9_.-]{0,63}$/D', $reason) !== 1) {
            throw new InvalidArgumentException('An integrity error reason is a short identifier.');
        }
        parent::__construct($message !== '' ? $message : "App attestation failed: {$reason}", $code);
    }
}
