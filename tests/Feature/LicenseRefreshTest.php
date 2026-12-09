<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use App\Models\License;
use App\Models\LicenseActivation;
use App\Models\User;
use App\Services\LicenseJwtService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class LicenseRefreshTest extends TestCase
{
    use RefreshDatabase;

    /** @return array{0: License, 1: string, 2: AppAccount} */
    private function activated(string $expires = '+10 days'): array
    {
        $account = AppAccount::query()->create([
            'phone' => '252634000000',
            'username' => 'Mustaqbal',
            'password' => 'secret123',
        ]);
        $license = License::query()->create([
            'app_account_id' => $account->id,
            'key_hash' => hash('sha256', 'k'),
            'max_activations' => 1,
            'expires_at' => now()->modify($expires),
        ]);
        LicenseActivation::query()->create([
            'license_id' => $license->id,
            'device_id' => 'dev-1',
            'activated_at' => now(),
        ]);

        return [$license, app(LicenseJwtService::class)->issue($license, 'dev-1', $account), $account];
    }

    private function heartbeat(string $token): array
    {
        return $this->withToken($token)->postJson('/api/v1/device/heartbeat', [
            'device_id' => 'dev-1', 'monitor_running' => true,
        ])->assertOk()->json('license');
    }

    public function test_token_carries_real_license_end_beyond_token_ttl(): void
    {
        [$license, $token] = $this->activated('+200 days');
        $claims = app(LicenseJwtService::class)->decode($token);
        $this->assertSame($license->expires_at->getTimestamp(), $claims->lexp);
        // The token itself still ends at the 30-day TTL.
        $this->assertLessThan($claims->lexp, $claims->exp);
    }

    public function test_extending_on_portal_reaches_phone_via_heartbeat_and_refresh(): void
    {
        [$license, $token] = $this->activated();
        $admin = User::factory()->create();
        $newEnd = now()->addDays(90)->format('Y-m-d');

        $this->actingAs($admin)->post("/portal/licenses/{$license->id}/extend", ['expires_at' => $newEnd])
            ->assertRedirect();
        $license->refresh();
        $this->assertSame($newEnd, $license->expires_at->copy()->timezone(config('licensing.portal_timezone'))->format('Y-m-d'));

        $state = $this->heartbeat($token);
        $this->assertSame('ok', $state['status']);
        $this->assertSame($license->expires_at->getTimestamp(), $state['expires_at']);

        $fresh = $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])
            ->assertOk()->json('token');
        $this->assertSame($license->expires_at->getTimestamp(), app(LicenseJwtService::class)->decode($fresh)->lexp);
    }

    public function test_revoke_is_reported_and_refresh_refuses(): void
    {
        [$license, $token] = $this->activated();
        $admin = User::factory()->create();
        $this->actingAs($admin)->post("/portal/licenses/{$license->id}/revoke")->assertRedirect();

        $this->assertSame('revoked', $this->heartbeat($token)['status']);
        $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])
            ->assertStatus(403)->assertJson(['message' => 'License revoked']);
    }

    public function test_extend_needs_active_license_and_future_date(): void
    {
        [$license] = $this->activated();
        $admin = User::factory()->create();
        $this->actingAs($admin)->post("/portal/licenses/{$license->id}/extend", ['expires_at' => now()->format('Y-m-d')])
            ->assertSessionHasErrors('expires_at');
        $license->update(['revoked_at' => now()]);
        $before = $license->expires_at->getTimestamp();
        $this->actingAs($admin)->post("/portal/licenses/{$license->id}/extend", ['expires_at' => now()->addDays(60)->format('Y-m-d')]);
        $this->assertSame($before, $license->refresh()->expires_at->getTimestamp());
    }

    /** Token past its 30-day `exp` while the paid license still runs (e.g. 3-month license, month 2). */
    private function expiredTokenFor(int $daysAgo = 35): array
    {
        [$license, $fresh] = $this->activated('+90 days');
        // Same claims, re-signed with the real key, as if issued $daysAgo with the 30-day TTL.
        $claims = (array) app(LicenseJwtService::class)->decode($fresh);
        $issued = time() - $daysAgo * 86400;
        $claims['iat'] = $claims['nbf'] = $issued;
        $claims['exp'] = $issued + 30 * 86400;
        $token = \Firebase\JWT\JWT::encode($claims, file_get_contents(config('licensing.private_key_path')), 'RS256');

        return [$license, $token];
    }

    public function test_expired_token_is_renewed_while_license_still_valid(): void
    {
        [$license, $token] = $this->expiredTokenFor();
        // Other endpoints still refuse the expired token.
        $this->assertThrows(fn () => app(LicenseJwtService::class)->decode($token), \InvalidArgumentException::class);

        $fresh = $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])
            ->assertOk()->json('token');
        $claims = app(LicenseJwtService::class)->decode($fresh);
        $this->assertGreaterThan(time(), $claims->exp);
        $this->assertSame($license->expires_at->getTimestamp(), $claims->lexp);
    }

    public function test_expired_token_refresh_still_refuses_revoked_ended_or_other_device(): void
    {
        [$license, $token] = $this->expiredTokenFor();

        $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-2'])
            ->assertStatus(403)->assertJson(['message' => 'Device mismatch']);

        $license->update(['revoked_at' => now()]);
        $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])
            ->assertStatus(403)->assertJson(['message' => 'License revoked']);

        $license->update(['revoked_at' => null, 'expires_at' => now()->subDay()]);
        $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])
            ->assertOk(); // expired: stays signed in, `lexp` in the past turns automation off
        $claims = app(LicenseJwtService::class)->decode($this->withToken($token)
            ->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])->json('token'));
        $this->assertLessThan(time(), $claims->lexp);
    }

    public function test_token_expired_beyond_grace_is_refused(): void
    {
        config(['licensing.jwt.refresh_grace_seconds' => 86400]);
        [, $token] = $this->expiredTokenFor(35);
        $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])
            ->assertStatus(401);
    }
}
