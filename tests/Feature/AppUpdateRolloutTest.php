<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use App\Models\AppReleaseRollout;
use App\Models\DeviceStatus;
use App\Models\License;
use App\Models\User;
use App\Services\LicenseJwtService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Support\Facades\File;
use Tests\TestCase;

class AppUpdateRolloutTest extends TestCase
{
    use RefreshDatabase;

    private string $tmp;

    protected function setUp(): void
    {
        parent::setUp();
        // Two published releases: 10 (stable) and 11 (new). Real release files are not touched.
        $this->tmp = sys_get_temp_dir().'/nasiye-updates-'.uniqid();
        File::makeDirectory($this->tmp.'/manifests/releases', 0755, true);
        File::makeDirectory($this->tmp.'/apks', 0755, true);
        foreach ([10 => '1.0.10', 11 => '1.0.11'] as $code => $name) {
            $m = ['versionCode' => $code, 'versionName' => $name, 'url' => "nasiye-$name.apk",
                'sha256' => str_repeat((string) ($code % 10), 64), 'notes' => '', 'mandatory' => false];
            File::put($this->tmp."/manifests/releases/$code.json", json_encode($m));
            File::put($this->tmp."/apks/nasiye-$name.apk", 'apk');
            if ($code === 11) {
                File::put($this->tmp.'/manifests/latest.json', json_encode($m));
            }
        }
        config(['updates.manifest_dir' => $this->tmp.'/manifests', 'updates.apk_dir' => $this->tmp.'/apks']);
        AppReleaseRollout::query()->delete();
        AppReleaseRollout::query()->create(['version_code' => 10, 'mode' => 'everyone']);
    }

    protected function tearDown(): void
    {
        File::deleteDirectory($this->tmp);
        parent::tearDown();
    }

    private function account(string $phone, bool $tester): AppAccount
    {
        $a = AppAccount::query()->create(['phone' => $phone, 'username' => 'u'.$phone, 'password' => 'secret123']);
        $a->update(['update_tester' => $tester]);

        return $a;
    }

    private function tokenFor(AppAccount $account): string
    {
        $license = License::query()->create([
            'app_account_id' => $account->id,
            'key_hash' => hash('sha256', 'k'.$account->id),
            'max_activations' => 1,
            'expires_at' => now()->addMonth(),
        ]);

        return app(LicenseJwtService::class)->issue($license, 'dev-'.$account->id, $account);
    }

    private function heartbeatFrom(AppAccount $account, string $ip, int $minutesAgo = 1): void
    {
        DeviceStatus::query()->create([
            'app_account_id' => $account->id, 'device_id' => 'dev-'.$account->id.'-'.$ip,
            'app_version' => '1.0.9', 'app_version_code' => 9,
            'last_seen_at' => now()->subMinutes($minutesAgo), 'last_ip' => $ip,
        ]);
    }

    private function manifest(?string $token = null, string $ip = '10.0.0.1')
    {
        $this->flushHeaders(); // headers stick between requests in a test

        return $this->withHeaders($token ? ['Authorization' => "Bearer $token"] : [])
            ->withServerVariables(['REMOTE_ADDR' => $ip])
            ->getJson('/updates/latest.json')->assertOk();
    }

    public function test_testers_get_the_new_release_others_keep_the_stable_one(): void
    {
        $tester = $this->tokenFor($this->account('252634000001', true));
        $other = $this->tokenFor($this->account('252634000002', false));

        $this->manifest($tester)->assertJson(['versionCode' => 11]);
        $this->manifest($other)->assertJson(['versionCode' => 10]);
        $this->manifest()->assertJson(['versionCode' => 10]);
        $this->manifest('not-a-jwt')->assertJson(['versionCode' => 10]);
    }

    public function test_old_app_without_token_is_recognised_by_its_heartbeat_address(): void
    {
        $tester = $this->account('252634000001', true);
        $this->heartbeatFrom($tester, '41.78.1.1');

        $this->manifest(null, '41.78.1.1')->assertJson(['versionCode' => 11]);
        // Another address: unknown phone, stable release.
        $this->manifest(null, '41.78.9.9')->assertJson(['versionCode' => 10]);
    }

    public function test_address_shared_by_two_customers_or_stale_is_not_trusted(): void
    {
        $tester = $this->account('252634000001', true);
        $other = $this->account('252634000002', false);
        $this->heartbeatFrom($tester, '41.78.1.1');
        $this->heartbeatFrom($other, '41.78.1.1');
        $this->manifest(null, '41.78.1.1')->assertJson(['versionCode' => 10]);

        $this->heartbeatFrom($tester, '41.78.2.2', 60);
        $this->manifest(null, '41.78.2.2')->assertJson(['versionCode' => 10]);
    }

    public function test_heartbeat_records_the_address(): void
    {
        $account = $this->account('252634000003', true);
        $token = $this->tokenFor($account);
        \App\Models\LicenseActivation::query()->create([
            'license_id' => License::query()->where('app_account_id', $account->id)->value('id'),
            'device_id' => 'dev-'.$account->id, 'activated_at' => now(),
        ]);

        $this->withHeaders(['Authorization' => "Bearer $token"])
            ->withServerVariables(['REMOTE_ADDR' => '41.78.3.3'])
            ->postJson('/api/v1/device/heartbeat', [
                'device_id' => 'dev-'.$account->id, 'app_version' => '1.0.9', 'app_version_code' => 9,
                'monitor_running' => true,
            ])->assertOk();

        $this->assertSame('41.78.3.3', DeviceStatus::query()->where('app_account_id', $account->id)->value('last_ip'));
        $this->manifest(null, '41.78.3.3')->assertJson(['versionCode' => 11]);
    }

    public function test_everyone_and_paused_modes_from_the_portal(): void
    {
        $tester = $this->tokenFor($this->account('252634000001', true));
        $admin = User::factory()->create();

        $this->actingAs($admin)->get('/portal/app-updates')->assertOk()->assertSee('Release to everyone');

        $this->actingAs($admin)->post('/portal/app-updates/mode', ['version_code' => 11, 'mode' => 'everyone'])->assertRedirect();
        $this->manifest()->assertJson(['versionCode' => 11]);

        $this->actingAs($admin)->post('/portal/app-updates/mode', ['version_code' => 11, 'mode' => 'paused', 'note' => 'clients report USSD issue'])->assertRedirect();
        $this->manifest()->assertJson(['versionCode' => 10]);
        $this->manifest($tester)->assertJson(['versionCode' => 10]);
        $this->actingAs($admin)->get('/portal/app-updates')->assertSee('clients report USSD issue');

        $this->actingAs($admin)->post('/portal/app-updates/mode', ['version_code' => 11, 'mode' => 'testers'])->assertRedirect();
        $this->manifest($tester)->assertJson(['versionCode' => 11]);
        $this->manifest()->assertJson(['versionCode' => 10]);
    }

    public function test_nothing_offered_means_up_to_date(): void
    {
        AppReleaseRollout::query()->where('version_code', 10)->update(['mode' => 'paused']);
        $this->manifest()->assertJson(['versionCode' => 0, 'held' => true]);
    }

    public function test_portal_marks_test_clients(): void
    {
        $account = $this->account('252634000003', false);
        $token = $this->tokenFor($account);
        $admin = User::factory()->create();

        $this->manifest($token)->assertJson(['versionCode' => 10]);
        $this->actingAs($admin)->post("/portal/app-updates/testers/{$account->id}")->assertRedirect();
        $this->assertTrue($account->fresh()->update_tester);
        $this->manifest($token)->assertJson(['versionCode' => 11]);
    }

    public function test_only_signed_in_admins_can_change_rollout(): void
    {
        $this->post('/portal/app-updates/mode', ['version_code' => 11, 'mode' => 'everyone'])->assertRedirect('/portal/login');
        $this->assertSame('testers', app(\App\Services\AppReleaseService::class)->modeFor(11));
    }

    public function test_pausing_every_release_stops_all_updates_from_the_portal(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/app-updates/mode', ['version_code' => 11, 'mode' => 'paused'])->assertRedirect();
        $this->manifest()->assertJson(['versionCode' => 10]);
        $this->actingAs($admin)->get('/portal/app-updates')->assertOk()->assertSee('All releases')->assertSee('an older release');

        // The older release can be paused too: no phone is offered anything.
        $this->actingAs($admin)->post('/portal/app-updates/mode', ['version_code' => 10, 'mode' => 'paused'])
            ->assertSessionHas('status', fn ($m) => str_contains($m, 'offered no update'));
        $this->manifest()->assertJson(['versionCode' => 0]);
    }
}
