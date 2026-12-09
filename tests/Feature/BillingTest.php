<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use App\Models\License;
use App\Models\LicensePayment;
use App\Models\LicensePlan;
use App\Models\PaymentChannel;
use App\Services\LicenseJwtService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class BillingTest extends TestCase
{
    use RefreshDatabase;

    private function account(): AppAccount
    {
        config(['licensing.key_salt' => 'salt']);

        return AppAccount::query()->create(['phone' => '252634000001', 'username' => 'u1', 'password' => 'secret123']);
    }

    private function login(): \Illuminate\Testing\TestResponse
    {
        return $this->postJson('/api/v1/auth/login', ['phone' => '252634000001', 'password' => 'secret123', 'device_id' => 'dev-1']);
    }

    public function test_phone_password_login_works_with_expired_license_and_payment_extends_it(): void
    {
        $account = $this->account();
        $license = License::query()->create(['app_account_id' => $account->id, 'key_hash' => 'h', 'max_activations' => 1, 'expires_at' => now()->subDays(2)]);

        $token = $this->login()->assertOk()->json('token');
        $claims = app(LicenseJwtService::class)->decode($token);
        $this->assertSame((string) $license->id, $claims->lid);
        $this->assertLessThan(time(), $claims->lexp);

        $plan = LicensePlan::query()->create(['name' => '1 month', 'days' => 30, 'price' => 10, 'currency' => 'USD', 'is_active' => true]);
        $channel = PaymentChannel::query()->create(['name' => 'eDahab', 'account_number' => '123', 'is_active' => true]);

        $this->withToken($token)->postJson('/api/v1/billing', ['device_id' => 'dev-1'])
            ->assertOk()->assertJsonPath('license.status', 'expired')->assertJsonCount(1, 'plans');

        $this->withToken($token)->postJson('/api/v1/billing/payments', [
            'device_id' => 'dev-1', 'plan_id' => $plan->id, 'channel_id' => $channel->id, 'reference' => 'ef 26.1',
        ])->assertCreated();
        $this->withToken($token)->postJson('/api/v1/billing/payments', [
            'device_id' => 'dev-1', 'plan_id' => $plan->id, 'channel_id' => $channel->id, 'reference' => 'EF26.1',
        ])->assertStatus(422);

        LicensePayment::query()->firstOrFail()->approve();
        $this->assertTrue($license->fresh()->isUsable());
        $this->assertSame(now()->addDays(30)->format('Y-m-d'), $license->fresh()->expires_at->format('Y-m-d'));

        $fresh = $this->withToken($token)->postJson('/api/v1/license/refresh', ['device_id' => 'dev-1'])->assertOk()->json('token');
        $this->assertGreaterThan(time(), app(LicenseJwtService::class)->decode($fresh)->lexp);
    }

    public function test_account_without_license_gets_default_trial(): void
    {
        $this->account();
        config(['licensing.trial_days' => 3]);
        $token = $this->login()->assertOk()->json('token');
        $this->assertGreaterThan(time() + 2 * 86400, app(LicenseJwtService::class)->decode($token)->lexp);
    }

    public function test_add_days_counts_from_today_when_ended(): void
    {
        $account = $this->account();
        $license = License::query()->create(['app_account_id' => $account->id, 'key_hash' => 'h', 'max_activations' => 1, 'expires_at' => now()->subDays(10), 'revoked_at' => now()]);
        $license->addDays(7);
        $this->assertTrue($license->fresh()->isUsable());
        $this->assertSame(now()->addDays(7)->format('Y-m-d'), $license->fresh()->expires_at->format('Y-m-d'));
    }
}
