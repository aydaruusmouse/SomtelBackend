<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use App\Models\DeviceEvent;
use App\Models\DeviceStatus;
use App\Models\License;
use App\Models\LicenseActivation;
use App\Models\User;
use App\Services\LicenseJwtService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class DeviceHeartbeatTest extends TestCase
{
    use RefreshDatabase;

    private function activatedDevice(string $deviceId = 'dev-1'): array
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
            'expires_at' => now()->addMonth(),
        ]);
        LicenseActivation::query()->create([
            'license_id' => $license->id,
            'device_id' => $deviceId,
            'activated_at' => now(),
        ]);
        $token = app(LicenseJwtService::class)->issue($license, $deviceId, $account);

        return [$account, $token];
    }

    private function payload(array $overrides = []): array
    {
        return array_merge([
            'device_id' => 'dev-1',
            'app_version' => '1.3.9',
            'app_version_code' => 13,
            'monitor_running' => true,
            'mode' => 'sms',
            'accessibility_enabled' => true,
            'battery_pct' => 80,
            'charging' => true,
            'last_balance' => '12.50',
            'last_transfer_amount' => '5.00',
            'last_transfer_at_ms' => now()->subMinutes(2)->getTimestampMs(),
            'last_transfer_status' => 'sent',
            'today_sent' => 3,
            'today_sent_sum' => '20.00',
        ], $overrides);
    }

    public function test_heartbeat_stores_latest_status(): void
    {
        [$account, $token] = $this->activatedDevice();

        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload())
            ->assertOk()->assertJson(['ok' => true]);
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload(['today_sent' => 4]))
            ->assertOk();

        $this->assertSame(1, DeviceStatus::query()->count());
        $status = DeviceStatus::query()->first();
        $this->assertSame($account->id, $status->app_account_id);
        $this->assertSame(4, $status->today_sent);
        $this->assertSame('12.50', $status->last_balance);
        $this->assertSame('online', $status->state());
        $this->assertSame('1.3.9', LicenseActivation::query()->first()->app_version);
    }

    public function test_rejects_missing_token_and_wrong_device(): void
    {
        [, $token] = $this->activatedDevice();

        $this->postJson('/api/v1/device/heartbeat', $this->payload())->assertStatus(401);
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload(['device_id' => 'other']))
            ->assertStatus(403);
        $this->assertSame(0, DeviceStatus::query()->count());
    }

    public function test_states(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload(['accessibility_enabled' => false]))
            ->assertOk();
        $status = DeviceStatus::query()->first();
        $this->assertSame('problem', $status->state());
        $this->assertContains('Accessibility off', $status->problems());

        $status->update(['last_seen_at' => now()->subMinutes(30)]);
        $this->assertSame('offline', $status->fresh()->state());

        $status->update(['monitor_running' => false]);
        $this->assertSame('stopped', $status->fresh()->state());
    }

    public function test_portal_devices_page_renders(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload([
            'last_error' => 'Balance check failed',
            'last_error_at_ms' => now()->getTimestampMs(),
        ]))->assertOk();

        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/devices')
            ->assertOk()
            ->assertSee('Mustaqbal')
            ->assertSee('Needs attention')
            ->assertSee('Balance check failed');
        $this->actingAs($admin)->get('/portal/devices?filter=offline')
            ->assertOk()
            ->assertSee('No phones in this group');
    }

    public function test_offline_events_are_stored_once_and_marked_late(): void
    {
        [, $token] = $this->activatedDevice();
        $events = [
            ['id' => 'e1', 'type' => 'transfer', 'at_ms' => now()->subHour()->getTimestampMs(), 'amount' => '25.00', 'status' => 'sent', 'message' => 'Sent $25.00'],
            ['id' => 'e2', 'type' => 'error', 'at_ms' => now()->subMinutes(50)->getTimestampMs(), 'message' => 'Balance check failed'],
        ];

        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload(['events' => $events]))
            ->assertOk()->assertJson(['events' => 2]);
        // Response lost on a bad connection → the phone sends the same events again.
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload(['events' => $events]))
            ->assertOk();

        $this->assertSame(2, DeviceEvent::query()->count());
        $transfer = DeviceEvent::query()->where('client_event_id', 'e1')->first();
        $this->assertSame('25.00', $transfer->amount);
        $this->assertTrue($transfer->wasDelayed());
    }

    public function test_rejects_unknown_event_type(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload([
            'events' => [['id' => 'x', 'type' => 'hack', 'at_ms' => 1]],
        ]))->assertStatus(422);
        $this->assertSame(0, DeviceEvent::query()->count());
    }

    public function test_device_history_page_renders(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload([
            'events' => [['id' => 'e1', 'type' => 'transfer', 'at_ms' => now()->subHours(2)->getTimestampMs(), 'amount' => '7.50', 'status' => 'unconfirmed']],
        ]))->assertOk();

        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/devices/'.DeviceStatus::query()->first()->id)
            ->assertOk()
            ->assertSee('$7.50')
            ->assertSee('unconfirmed')
            ->assertSee('sent late');
    }

    public function test_error_log_lines_are_stored_and_shown(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload([
            'logs' => [
                ['at_ms' => now()->subMinutes(30)->getTimestampMs(), 'level' => 'W', 'tag' => 'wrong_screen', 'text' => 'Transfer step 5: menu on screen, step expects input — wrong screen'],
                ['at_ms' => now()->subMinutes(5)->getTimestampMs(), 'level' => 'E', 'tag' => 'balance_failed', 'text' => 'Balance check: SMS startup: cycle error on attempt=2'],
                ['at_ms' => now()->subMinutes(5)->getTimestampMs(), 'level' => 'W', 'tag' => 'SarifAuto', 'text' => 'old raw noise line'],
            ],
        ]))->assertOk()->assertJson(['logs' => 3]);

        $this->assertSame(3, \App\Models\DeviceLog::query()->count());

        $admin = User::factory()->create();
        $id = DeviceStatus::query()->first()->id;
        $this->actingAs($admin)->get("/portal/devices/{$id}?view=logs")
            ->assertOk()->assertSee('wrong screen')->assertSee('cycle error')->assertSee('sent late')
            ->assertSee('Wrong USSD screen')->assertSee('Balance not read')->assertDontSee('old raw noise line');
        $this->actingAs($admin)->get("/portal/devices/{$id}?view=logs&q=cycle")
            ->assertOk()->assertSee('cycle error')->assertDontSee('wrong screen');
        $this->actingAs($admin)->get("/portal/devices/{$id}")->assertOk()->assertSee('Problems');
    }

    public function test_rejects_bad_log_level(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload([
            'logs' => [['at_ms' => 1, 'level' => 'X', 'text' => 'x']],
        ]))->assertStatus(422);
    }

    public function test_phone_model_is_stored_and_shown(): void
    {
        [, $token] = $this->activatedDevice();
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload([
            'device_maker' => 'samsung', 'device_model' => 'SM-A042F', 'device_name' => 'Galaxy A04e', 'android_version' => '13',
        ]))->assertOk();
        // An old app's report (no model) keeps the stored model.
        $this->withToken($token)->postJson('/api/v1/device/heartbeat', $this->payload())->assertOk();

        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/devices')->assertOk()->assertSee('Galaxy A04e (SM-A042F) · Android 13');
        $this->actingAs($admin)->get('/portal/devices?q=A04e')->assertOk()->assertSee('Galaxy A04e');
    }
}
