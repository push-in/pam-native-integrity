<?php

declare(strict_types=1);

namespace Pam\Integrity;

/** How the native module answered one call (wire values of pam-native.idl.json). */
enum IntegrityStatus: int
{
    case Done = 1;
    case Unavailable = 2;
    case Failed = 3;
}
