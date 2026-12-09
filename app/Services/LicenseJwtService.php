<?php

namespace App\Services;

use App\Models\AppAccount;
use App\Models\License;
use Firebase\JWT\ExpiredException;
use Firebase\JWT\JWT;
use Firebase\JWT\Key;
use Firebase\JWT\SignatureInvalidException;
use Illuminate\Support\Str;
use UnexpectedValueException;

class LicenseJwtService
{
    public function readPublicKeyPem(): string
    {
        $keyPath = (string) config('licensing.public_key_path');
        if (! is_readable($keyPath)) {
            throw new \RuntimeException(
                'License public key not readable at '.$keyPath.'. Fix storage/keys permissions for PHP-FPM user.'
            );
        }
        $public = file_get_contents($keyPath);
        if ($public === false || trim($public) === '') {
            throw new \RuntimeException('License public key missing at '.$keyPath);
        }

        return trim($public);
    }

    public function issue(License $license, string $deviceId, ?AppAccount $account = null, bool $allowExpiredLicense = false): string
    {
        $cfg = config('licensing.jwt');
        $now = time();
        $ttl = max(60, (int) $cfg['ttl_seconds']);
        $exp = $this->resolveTokenExpUnix($license, $now, $ttl, $allowExpiredLicense);

        $keyPath = (string) config('licensing.private_key_path');
        if (! is_readable($keyPath)) {
            throw new \RuntimeException(
                'License private key not readable at '.$keyPath.'. Fix: chown nginx:nginx storage/keys/private.pem && chmod 640 storage/keys/private.pem'
            );
        }
        $private = file_get_contents($keyPath);
        if ($private === false || $private === '') {
            throw new \RuntimeException('License private key missing. Generate storage/keys/private.pem');
        }

        $payload = [
            'iss' => $cfg['issuer'],
            'aud' => $cfg['audience'],
            'iat' => $now,
            'nbf' => $now,
            'exp' => $exp,
            'jti' => (string) Str::uuid(),
            'sub' => (string) $license->id,
            'lid' => (string) $license->id,
            'did' => $deviceId,
            // Real license end (unix seconds, 0 = no end date). `exp` is capped at the token TTL, so the
            // app shows and reminds about this one, and refreshes the token before `exp`.
            'lexp' => $license->expires_at?->getTimestamp() ?? 0,
            // Days the app keeps sending after `lexp` ("sending stops in N day(s)"), set on the portal.
            'grace' => \App\Models\BillingSetting::current()->grace_days,
        ];

        if ($account !== null) {
            $payload['aid'] = (string) $account->id;
            $payload['phone'] = $account->phone;
        }

        return JWT::encode($payload, $private, 'RS256');
    }

    /**
     * @return object{sub:string,lid:string,did:string,exp:int,iat:int,jti:string}
     */
    public function decode(string $jwt, bool $allowExpired = false): object
    {
        $public = file_get_contents(config('licensing.public_key_path'));
        if ($public === false || $public === '') {
            throw new \RuntimeException('License public key missing.');
        }

        $cfg = config('licensing.jwt');

        try {
            $decoded = JWT::decode($jwt, new Key($public, 'RS256'));
        } catch (ExpiredException $e) {
            // The signature was already checked when this is thrown. A token past its 30-day `exp`
            // may still be swapped for a new one (refresh only) while the license itself is valid;
            // the caller re-checks revoke / expiry / activation in the database.
            $graceSeconds = max(0, (int) ($cfg['refresh_grace_seconds'] ?? 0));
            $payload = $e->getPayload();
            $expiredFor = time() - (int) ($payload->exp ?? 0);
            if (! $allowExpired || $expiredFor > $graceSeconds) {
                throw new \InvalidArgumentException('Invalid token', 0, $e);
            }
            $decoded = $payload;
        } catch (SignatureInvalidException|UnexpectedValueException $e) {
            throw new \InvalidArgumentException('Invalid token', 0, $e);
        }

        if (($decoded->iss ?? null) !== $cfg['issuer']) {
            throw new \InvalidArgumentException('Invalid issuer');
        }
        if (($decoded->aud ?? null) !== $cfg['audience']) {
            throw new \InvalidArgumentException('Invalid audience');
        }

        return $decoded;
    }

    /**
     * JWT lifetime is the shorter of configured TTL and portal [License::expires_at] (when set).
     */
    private function resolveTokenExpUnix(License $license, int $now, int $ttl, bool $allowExpiredLicense = false): int
    {
        $exp = $now + $ttl;
        if ($license->expires_at !== null) {
            $licenseEnd = $license->expires_at->getTimestamp();
            if ($licenseEnd <= $now) {
                if ($allowExpiredLicense) {
                    // Signed-in but expired: the token stays valid so the app can renew in place;
                    // `lexp` (in the past) tells it automation is off.
                    return $now + $ttl;
                }
                throw new \RuntimeException('License already expired');
            }
            $exp = min($exp, $licenseEnd);
        }

        return max($now + 60, $exp);
    }
}
