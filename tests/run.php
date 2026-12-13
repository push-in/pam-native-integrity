<?php

declare(strict_types=1);

require dirname(__DIR__).'/vendor/autoload.php';

use Pam\Integrity\Integrity;
use Pam\Integrity\IntegrityError;
use Pam\Integrity\IntegrityException;
use Pam\Integrity\IntegrityPluginProvider;
use Pam\Integrity\IntegrityStatus;
use Pam\Integrity\IntegrityUnavailable;
use Pam\Native\Async\Thenable;
use Pam\Native\ModuleResultStatus;
use Pam\Native\Modules\NativeModuleResult;
use Pam\Native\Modules\NativeModules;
use Pam\Native\Plugin\PluginProvider;
use Pam\Native\PluginKit\ManifestValidator;
use Pam\Native\Testing\FakeNativeModuleTransport;
use Pam\Native\Tooling\MobileRuntimeAudit;

final class Tally
{
    public static int $passed = 0;
    public static int $failed = 0;
}

function check(string $name, Closure $test): void
{
    try {
        $test();
        ++Tally::$passed;
    } catch (Throwable $error) {
        ++Tally::$failed;
        fwrite(STDERR, "FAIL {$name}: ".$error::class.': '.$error->getMessage()."\n");
    }
}

function same(mixed $expected, mixed $actual, string $what = 'value'): void
{
    if ($expected !== $actual) {
        throw new RuntimeException($what.': expected '.var_export($expected, true).', got '.var_export($actual, true));
    }
}

/**
 * @param array<array-key, mixed> $expected
 * @param array<array-key, mixed> $actual
 */
function sameKeys(array $expected, array $actual, string $what): void
{
    ksort($expected);
    ksort($actual);
    same($expected, $actual, $what);
}

function throws(string $class, Closure $test): void
{
    try {
        $test();
    } catch (Throwable $error) {
        if ($error instanceof $class) {
            return;
        }
        throw new RuntimeException("expected {$class}, got ".$error::class.': '.$error->getMessage(), 0, $error);
    }
    throw new RuntimeException("expected {$class}, nothing was thrown");
}

/** The fulfilled value of a settled Thenable; fails on a rejection or a pending promise. */
function fulfilled(Thenable $promise): mixed
{
    $settled = false;
    $value = null;
    $promise->then(
        static function (mixed $result) use (&$settled, &$value): void {
            $settled = true;
            $value = $result;
        },
        static function (Throwable $error): never {
            throw new RuntimeException('the call rejected: '.$error::class.' '.$error->getMessage(), 0, $error);
        },
    );
    if (!$settled) {
        throw new RuntimeException('the call did not fulfill (state '.$promise->state()->name.')');
    }

    return $value;
}

/** The rejection of a settled Thenable; fails when it fulfilled or is pending. */
function rejection(Thenable $promise): IntegrityException
{
    $reason = null;
    $promise->then(
        static function (mixed $value): never {
            throw new RuntimeException('the call fulfilled with '.var_export($value, true));
        },
        static function (Throwable $error) use (&$reason): void {
            $reason = $error;
        },
    );
    if (!$reason instanceof IntegrityException) {
        throw new RuntimeException('the call did not reject with an IntegrityException (state '.$promise->state()->name.')');
    }

    return $reason;
}

function fake(): FakeNativeModuleTransport
{
    $transport = new FakeNativeModuleTransport();
    NativeModules::useTransport($transport);

    return $transport;
}

/** @return array<string, string|int|float|bool> */
function sentPayload(FakeNativeModuleTransport $transport): array
{
    $call = $transport->lastCall() ?? throw new RuntimeException('no native call was made');

    return (new NativeModuleResult(ModuleResultStatus::Success, $call->payload))->values();
}

/**
 * One native answer to $method.
 *
 * @param array<string, string|int|float|bool> $values
 */
function answered(string $method, array $values, Closure $call): Thenable
{
    $transport = fake();
    $transport->succeed(Integrity::MODULE, $method, $values);
    $promise = $call();
    $transport->assertSatisfied();

    return $promise;
}

$hash = hash('sha256', 'challenge-from-the-server|POST /pay', true);
$methods = [
    'prepare' => static fn (): Thenable => Integrity::prepare(123456789012),
    'requestToken' => static fn (): Thenable => Integrity::requestToken('aGFzaA=='),
    'generateKey' => static fn (): Thenable => Integrity::generateKey(),
    'attestKey' => static fn (): Thenable => Integrity::attestKey('key-1', $hash),
    'generateAssertion' => static fn (): Thenable => Integrity::generateAssertion('key-1', $hash),
];

check('isSupported is the native answer', static function (): void {
    same(true, fulfilled(answered('isSupported', ['status' => 1, 'supported' => true], Integrity::isSupported(...))), 'supported');
    same(false, fulfilled(answered('isSupported', ['status' => 1, 'supported' => false], Integrity::isSupported(...))), 'not supported');
});

check('isSupported is false on a host without the native module', static function (): void {
    $transport = fake();
    $transport->fail(Integrity::MODULE, 'isSupported', 'Unknown native module integrity');
    same(false, fulfilled(Integrity::isSupported()));
});

check('an isSupported answer outside the contract is invalidResponse', static function (): void {
    foreach ([['status' => 1], ['status' => 1, 'supported' => 1], ['status' => 3, 'error' => 'X'], ['supported' => true]] as $values) {
        $error = rejection(answered('isSupported', $values, Integrity::isSupported(...)));
        same(IntegrityError::class, $error::class, json_encode($values, JSON_THROW_ON_ERROR));
        same(Integrity::ERROR_INVALID_RESPONSE, $error->reason, 'reason');
    }
});

check('prepare sends the cloud project number and fulfills with null', static function (): void {
    $transport = fake();
    $transport->succeed(Integrity::MODULE, 'prepare', ['status' => 1]);
    same(null, fulfilled(Integrity::prepare(123456789012)));
    same(['cloudProjectNumber' => 123456789012], sentPayload($transport), 'payload');
});

check('requestToken sends the request hash and fulfills with the token', static function (): void {
    $transport = fake();
    $transport->succeed(Integrity::MODULE, 'requestToken', ['status' => 1, 'value' => 'eyJhbGciOi.token']);
    $requestHash = str_repeat('h', Integrity::MAX_REQUEST_HASH_LENGTH);
    same('eyJhbGciOi.token', fulfilled(Integrity::requestToken($requestHash)));
    same(['requestHash' => $requestHash], sentPayload($transport), 'payload');
});

check('invalid arguments are rejected before any native call', static function (): void {
    $transport = fake();
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::prepare(0));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::prepare(-5));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::requestToken(''));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::requestToken(str_repeat('h', 501)));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::attestKey('', str_repeat("\0", 32)));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::attestKey(str_repeat('k', 257), str_repeat("\0", 32)));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::attestKey('key-1', 'challenge'));
    throws(InvalidArgumentException::class, static fn (): Thenable => Integrity::generateAssertion('key-1', hash('sha256', 'x')));
    same([], $transport->calls(), 'native calls');
});

check('App Attest calls send the key ID and the hash in base64', static function () use ($hash): void {
    $transport = fake();
    $transport->succeed(Integrity::MODULE, 'generateKey', ['status' => 1, 'value' => 'a2V5LWlk']);
    same('a2V5LWlk', fulfilled(Integrity::generateKey()), 'key ID');

    $attestation = base64_encode('attestation-object');
    $transport->succeed(Integrity::MODULE, 'attestKey', ['status' => 1, 'value' => $attestation]);
    same($attestation, fulfilled(Integrity::attestKey('a2V5LWlk', $hash)), 'attestation');
    sameKeys(['keyId' => 'a2V5LWlk', 'clientDataHash' => base64_encode($hash)], sentPayload($transport), 'attestKey payload');

    $assertion = base64_encode('assertion');
    $transport->succeed(Integrity::MODULE, 'generateAssertion', ['status' => 1, 'value' => $assertion]);
    same($assertion, fulfilled(Integrity::generateAssertion('a2V5LWlk', $hash)), 'assertion');
    sameKeys(['keyId' => 'a2V5LWlk', 'clientDataHash' => base64_encode($hash)], sentPayload($transport), 'generateAssertion payload');
    $transport->assertSatisfied();
});

check('Play without the Play Store is an IntegrityUnavailable with its code', static function () use ($methods): void {
    $error = rejection(answered('requestToken', ['status' => 2, 'error' => 'PLAY_STORE_NOT_FOUND', 'code' => -2], $methods['requestToken']));
    same(IntegrityUnavailable::class, $error::class, 'class');
    same('PLAY_STORE_NOT_FOUND', $error->reason, 'reason');
    same(-2, $error->getCode(), 'code');
});

check('a Play failure is an IntegrityError, retryable when Play says it is transient', static function () use ($methods): void {
    $network = rejection(answered('prepare', ['status' => 3, 'error' => 'NETWORK_ERROR', 'code' => -3], $methods['prepare']));
    same(IntegrityError::class, $network::class, 'class');
    same(['NETWORK_ERROR', -3, true], [$network->reason, $network->getCode(), $network instanceof IntegrityError && $network->isRetryable()]);

    $project = rejection(answered('prepare', ['status' => 3, 'error' => 'CLOUD_PROJECT_NUMBER_IS_INVALID', 'code' => -16], $methods['prepare']));
    same(false, $project instanceof IntegrityError && $project->isRetryable(), 'CLOUD_PROJECT_NUMBER_IS_INVALID retryable');
});

check('an App Attest failure keeps the DCError name and code', static function () use ($methods): void {
    $key = rejection(answered('generateAssertion', ['status' => 3, 'error' => 'invalidKey', 'code' => 3], $methods['generateAssertion']));
    same([IntegrityError::class, 'invalidKey', 3, false], [$key::class, $key->reason, $key->getCode(), $key instanceof IntegrityError && $key->isRetryable()]);

    $server = rejection(answered('attestKey', ['status' => 3, 'error' => 'serverUnavailable', 'code' => 4], $methods['attestKey']));
    same(true, $server instanceof IntegrityError && $server->isRetryable(), 'serverUnavailable retryable');

    $simulator = rejection(answered('generateKey', ['status' => 2, 'error' => 'featureUnsupported', 'code' => 1], $methods['generateKey']));
    same([IntegrityUnavailable::class, 'featureUnsupported'], [$simulator::class, $simulator->reason]);
});

check('a plugin reason has code 0 when the module leaves it out', static function () use ($methods): void {
    $error = rejection(answered('requestToken', ['status' => 3, 'error' => Integrity::ERROR_NOT_PREPARED], $methods['requestToken']));
    same([Integrity::ERROR_NOT_PREPARED, 0], [$error->reason, $error->getCode()]);
    $other = rejection(answered('generateKey', ['status' => 2, 'error' => Integrity::ERROR_OTHER_PLATFORM], $methods['generateKey']));
    same([IntegrityUnavailable::class, Integrity::ERROR_OTHER_PLATFORM], [$other::class, $other->reason]);
});

check('every method rejects with unsupported on a host without the native module', static function () use ($methods): void {
    foreach ($methods as $method => $call) {
        $transport = fake();
        $transport->fail(Integrity::MODULE, $method, 'Unknown native module integrity');
        $error = rejection($call());
        same([IntegrityUnavailable::class, Integrity::ERROR_UNSUPPORTED], [$error::class, $error->reason], $method);
    }
});

check('an answer outside the contract is invalidResponse', static function () use ($methods): void {
    $broken = [
        'requestToken' => [['status' => 1], ['status' => 1, 'value' => ''], ['status' => 1, 'value' => 7], ['status' => 9]],
        'generateKey' => [['status' => 1, 'value' => true], []],
        'attestKey' => [['status' => 1, 'value' => 'not base64!'], ['status' => 1]],
        'generateAssertion' => [['status' => 1, 'value' => '%%%']],
        'prepare' => [
            ['status' => 3],
            ['status' => 3, 'error' => 'NETWORK_ERROR', 'code' => '-3'],
            ['status' => 2, 'error' => 'not an identifier'],
            ['status' => 2, 'error' => 5],
            ['status' => '1'],
        ],
    ];
    foreach ($broken as $method => $cases) {
        foreach ($cases as $values) {
            $error = rejection(answered($method, $values, $methods[$method]));
            $case = $method.' '.json_encode($values, JSON_THROW_ON_ERROR);
            same(IntegrityError::class, $error::class, $case);
            same(Integrity::ERROR_INVALID_RESPONSE, $error->reason, $case);
        }
    }
});

check('a bridge that throws reaches the caller', static function (): void {
    fake();
    throws(LogicException::class, static fn (): Thenable => Integrity::generateKey());
});

check('an error reason is a short identifier', static function (): void {
    throws(InvalidArgumentException::class, static fn (): IntegrityError => new IntegrityError(''));
    throws(InvalidArgumentException::class, static fn (): IntegrityError => new IntegrityError('two words'));
    throws(InvalidArgumentException::class, static fn (): IntegrityUnavailable => new IntegrityUnavailable(str_repeat('a', 65)));
    same('App attestation failed: NETWORK_ERROR', (new IntegrityError('NETWORK_ERROR', -3))->getMessage(), 'message');
});

check('PHP matches the wire contract in pam-native.idl.json', static function (): void {
    $idl = json_decode((string) file_get_contents(dirname(__DIR__).'/pam-native.idl.json'), true, flags: JSON_THROW_ON_ERROR);
    if (!is_array($idl) || !is_array($idl['enums'] ?? null) || !is_array($idl['records'] ?? null)) {
        throw new RuntimeException('pam-native.idl.json has no enums or records');
    }
    $cases = [];
    foreach (IntegrityStatus::cases() as $case) {
        $cases[$case->name] = $case->value;
    }
    same($idl['enums']['IntegrityStatus'] ?? null, $cases, 'IntegrityStatus');
    $records = $idl['records'];
    same(['status', 'value', 'supported', 'error', 'code'], array_keys(is_array($records['IntegrityAnswer'] ?? null) ? $records['IntegrityAnswer'] : []), 'IntegrityAnswer fields');
    $payloads = ['PrepareRequest' => 'prepare', 'TokenRequest' => 'requestToken', 'KeyRequest' => 'attestKey'];
    foreach ($payloads as $record => $method) {
        $transport = fake();
        $transport->succeed(Integrity::MODULE, $method, ['status' => 1, 'value' => 'dg==']);
        match ($method) {
            'prepare' => Integrity::prepare(1),
            'requestToken' => Integrity::requestToken('h'),
            default => Integrity::attestKey('k', str_repeat("\1", 32)),
        };
        sameKeys(is_array($records[$record] ?? null) ? array_fill_keys(array_keys($records[$record]), true) : [], array_fill_keys(array_keys(sentPayload($transport)), true), $record);
    }
});

check('the plugin manifest is valid and names this provider', static function (): void {
    $root = dirname(__DIR__);
    $result = (new ManifestValidator())->validateFile($root.'/pam-native.plugin.json');
    if (!$result->passed()) {
        throw new RuntimeException('manifest: '.json_encode($result->diagnostics, JSON_THROW_ON_ERROR));
    }
    $manifest = json_decode((string) file_get_contents($root.'/pam-native.plugin.json'), true, flags: JSON_THROW_ON_ERROR);
    if (!is_array($manifest) || !is_array($manifest['php'] ?? null) || !is_array($manifest['modules'] ?? null)) {
        throw new RuntimeException('manifest has no php provider or modules');
    }
    $provider = $manifest['php']['provider'] ?? null;
    same(IntegrityPluginProvider::class, $provider, 'provider');
    same(true, is_string($provider) && is_a($provider, PluginProvider::class, true), 'the provider class loads and is a PluginProvider');
    $module = $manifest['modules'][0] ?? null;
    same(Integrity::MODULE, is_array($module) ? ($module['name'] ?? null) : null, 'module name');
    $android = is_array($manifest['android'] ?? null) ? $manifest['android'] : [];
    $ios = is_array($manifest['ios'] ?? null) ? $manifest['ios'] : [];
    same(false, isset($android['permissions']), 'no Android permission');
    same(false, isset($ios['entitlements']), 'no iOS entitlement');
});

check('the plugin reasons are the strings the native modules send', static function (): void {
    $root = dirname(__DIR__);
    $kotlin = (string) file_get_contents($root.'/android/src/main/kotlin/dev/pam/integrity/IntegrityAnswer.kt');
    $swift = (string) file_get_contents($root.'/ios/Sources/IntegrityAnswer.swift');
    $reasons = [Integrity::ERROR_OTHER_PLATFORM, Integrity::ERROR_UNEXPECTED];
    foreach ($reasons as $reason) {
        same(true, str_contains($kotlin, '"'.$reason.'"'), "Kotlin {$reason}");
        same(true, str_contains($swift, '"'.$reason.'"'), "Swift {$reason}");
    }
    same(true, str_contains($kotlin, '"'.Integrity::ERROR_NOT_PREPARED.'"'), 'Kotlin notPrepared');
});

check('src runs on the PAM mobile PHP runtime (MobileRuntimeAudit)', static function (): void {
    same([], (new MobileRuntimeAudit())->auditDirectory(dirname(__DIR__).'/src'), 'findings');
});

NativeModules::useTransport(null);
fwrite(STDOUT, Tally::$passed.' passed, '.Tally::$failed." failed\n");
exit(Tally::$failed === 0 ? 0 : 1);
