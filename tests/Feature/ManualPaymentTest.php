<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use App\Models\License;
use App\Models\LicensePayment;
use App\Models\LicensePlan;
use App\Models\User;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class ManualPaymentTest extends TestCase
{
    use RefreshDatabase;

    private function customer(string $name, ?\DateTimeInterface $expires): AppAccount
    {
        $a = AppAccount::query()->create(['phone' => '06'.random_int(10000000, 99999999), 'username' => $name, 'password' => 'secret123']);
        License::query()->create(['app_account_id' => $a->id, 'key_hash' => 'h'.$a->id, 'max_activations' => 1, 'expires_at' => $expires]);

        return $a;
    }

    public function test_admin_records_full_discounted_partial_and_non_extending_payments(): void
    {
        $admin = User::factory()->create();
        $plan = LicensePlan::query()->create(['name' => 'Monthly', 'days' => 30, 'price' => 15, 'currency' => 'USD', 'is_active' => true]);
        $full = $this->customer('Full Exchange', now()->subDays(2));
        $part = $this->customer('Part Exchange', now()->addDays(5));
        $noext = $this->customer('NoExt Exchange', now()->subDay());
        $never = $this->customer('Never Exchange', now()->addDays(40));

        $base = ['license_plan_id' => $plan->id, 'days' => 30, 'list_price' => 15, 'currency' => 'USD', 'method' => 'Cash', 'paid_at' => now()->toDateString()];

        // Full, with a $3 discount: pays 12 → paid in full, license +30 days from today (it had expired).
        $this->actingAs($admin)->post('/portal/billing/payments/record', $base + ['app_account_id' => $full->id, 'discount' => 3, 'amount' => 12, 'extend' => 1])
            ->assertRedirect()->assertSessionHas('status');
        $p = LicensePayment::query()->where('app_account_id', $full->id)->firstOrFail();
        $this->assertSame(LicensePayment::APPROVED, $p->status);
        $this->assertTrue($p->isManual());
        $this->assertFalse($p->isPartial());
        $this->assertSame($admin->id, $p->recorded_by);
        $this->assertSame(now()->addDays(30)->toDateString(), $full->primaryLicense()->expires_at->toDateString());

        // Partial: pays 10 of 15 → 5 due; license extended from its running end (+5 → +35).
        $this->actingAs($admin)->post('/portal/billing/payments/record', $base + ['app_account_id' => $part->id, 'discount' => 0, 'amount' => 10, 'extend' => 1])
            ->assertSessionHas('status', fn ($m) => str_contains($m, '$5.00 still due'));
        $this->assertSame(now()->addDays(35)->toDateString(), $part->primaryLicense()->expires_at->toDateString());

        // Not extended: license stays expired.
        $this->actingAs($admin)->post('/portal/billing/payments/record', $base + ['app_account_id' => $noext->id, 'amount' => 15]);
        $this->assertTrue($noext->primaryLicense()->expires_at->isPast());
        $this->assertNull(LicensePayment::query()->where('app_account_id', $noext->id)->first()->extended_to);

        // Discount bigger than the price is refused.
        $this->actingAs($admin)->post('/portal/billing/payments/record', $base + ['app_account_id' => $never->id, 'discount' => 20, 'amount' => 0])
            ->assertSessionHasErrors('discount');

        $page = $this->actingAs($admin)->get('/portal/customers')->assertOk();
        $page->assertSee('Paid · until')->assertSee('Partial · $5.00 due')->assertSee('Due · expired')->assertSee('Never paid');

        $row = fn (string $name) => '<td class="col-data">'.$name.'</td>';
        $this->actingAs($admin)->get('/portal/customers?pay=partial')->assertOk()->assertSee($row('Part Exchange'), false)->assertDontSee($row('Full Exchange'), false);
        $this->actingAs($admin)->get('/portal/customers?pay=due')->assertOk()->assertSee($row('NoExt Exchange'), false)->assertDontSee($row('Part Exchange'), false);
        $this->actingAs($admin)->get('/portal/customers?pay=never')->assertOk()->assertSee($row('Never Exchange'), false)->assertDontSee($row('Full Exchange'), false);
        $this->actingAs($admin)->get('/portal/customers?pay=paid')->assertOk()->assertSee($row('Full Exchange'), false)->assertDontSee($row('Never Exchange'), false);

        $this->actingAs($admin)->get('/portal/billing?status=approved')->assertOk()
            ->assertSee('Manual')->assertSee('Partial · 5.00 USD due')->assertSee('discount 3.00')->assertSee('license not extended')
            ->assertSee('Record payment');
    }

    public function test_guests_cannot_record(): void
    {
        $a = $this->customer('X', now());
        $this->post('/portal/billing/payments/record', ['app_account_id' => $a->id])->assertRedirect();
        $this->assertSame(0, LicensePayment::query()->count());
    }
}
