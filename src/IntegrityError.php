<?php

declare(strict_types=1);

namespace Pam\Integrity;

/**
 * The platform's attestation service failed this call. isRetryable() tells
 * the failures that the platforms document as transient: retry those later,
 * with exponential backoff.
 */
final class IntegrityError extends IntegrityException
{
    private const array RETRYABLE = [
        // Play Integrity (StandardIntegrityErrorCode).
        'NETWORK_ERROR',
        'TOO_MANY_REQUESTS',
        'CANNOT_BIND_TO_SERVICE',
        'GOOGLE_SERVER_UNAVAILABLE',
        'CLIENT_TRANSIENT_ERROR',
        'INTERNAL_ERROR',
        // App Attest (DCError.Code).
        'serverUnavailable',
    ];

    public function isRetryable(): bool
    {
        return in_array($this->reason, self::RETRYABLE, true);
    }
}
