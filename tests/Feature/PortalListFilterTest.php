<?php

namespace Tests\Feature;

use App\Models\Agent;
use App\Models\AppAccount;
use App\Models\User;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class PortalListFilterTest extends TestCase
{
    use RefreshDatabase;

    public function test_every_portal_table_accepts_search_and_dates(): void
    {
        $admin = User::factory()->create();
        AppAccount::query()->create(['phone' => '0611111111', 'username' => 'Alpha Exchange', 'password' => 'secret123']);
        AppAccount::query()->create(['phone' => '0622222222', 'username' => 'Beta Exchange', 'password' => 'secret123']);
        Agent::query()->create(['name' => 'Eid', 'phone' => '0633', 'email' => 'e@x.test', 'password' => 'secret123', 'code' => 'AG-T1']);

        // Table rows only: the payment form's customer list names everyone.
        $row = fn (string $n) => '<td class="col-data">'.$n.'</td>';
        $this->actingAs($admin)->get('/portal/customers?q=alpha')->assertOk()->assertSee($row('Alpha Exchange'), false)->assertDontSee($row('Beta Exchange'), false);
        $this->actingAs($admin)->get('/portal/customers?from=2000-01-01&to=2000-01-02')->assertOk()->assertDontSee($row('Alpha Exchange'), false);
        $today = now()->toDateString();
        $this->actingAs($admin)->get("/portal/customers?from={$today}&to={$today}")->assertOk()->assertSee($row('Alpha Exchange'), false);

        foreach (['/portal/agents', '/portal/billing?status=all', '/portal/devices', '/portal/ussd-flows', '/portal/app-updates'] as $url) {
            $sep = str_contains($url, '?') ? '&' : '?';
            $this->actingAs($admin)->get($url.$sep.'q=zz&from=2020-01-01&to=2030-01-01')->assertOk()->assertSee('name="q"', false);
        }
        $this->actingAs($admin)->get('/portal/app-updates?q=beta')->assertOk()->assertSee('Beta Exchange')->assertDontSee('Alpha Exchange');
    }
}
