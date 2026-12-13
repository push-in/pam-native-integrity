<?php

declare(strict_types=1);

namespace Pam\Integrity;

use Pam\Native\Plugin\PluginProvider;

/** Nothing to register: the plugin is the `integrity` native module and the Integrity facade. */
final class IntegrityPluginProvider implements PluginProvider
{
    public function register(): void
    {
    }

    public function boot(): void
    {
    }
}
