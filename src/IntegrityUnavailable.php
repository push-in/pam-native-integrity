<?php

declare(strict_types=1);

namespace Pam\Integrity;

/**
 * This device or build cannot attest the app this way, and asking again will
 * not change that: no App Attest (the iOS Simulator, some devices), no Google
 * Play Store or Play services, a method of the other platform, or a native
 * host built without this plugin. Fall back to a flow without attestation.
 */
final class IntegrityUnavailable extends IntegrityException
{
}
