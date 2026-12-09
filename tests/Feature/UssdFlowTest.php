<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use App\Models\License;
use App\Models\LicenseActivation;
use App\Models\User;
use App\Models\UssdFlow;
use App\Services\LicenseJwtService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class UssdFlowTest extends TestCase
{
    use RefreshDatabase;

    private function token(): string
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
            'device_id' => 'dev-1',
            'activated_at' => now(),
        ]);

        return app(LicenseJwtService::class)->issue($license, 'dev-1', $account);
    }

    private function merchantForm(array $overrides = []): array
    {
        return array_merge([
            'key' => 'merchant',
            'company' => 'telesom',
            'name' => 'Merchant payment',
            'recipient_label' => 'Merchant number',
            'success_words' => "Ayaad u dirtay\n\n",
            'is_active' => '1',
            'steps' => [
                ['type' => 'dial', 'value' => '*805*{RECIPIENT}*{AMOUNT}*{PIN2}#'],
                ['type' => 'pin1', 'value' => ''],
            ],
        ], $overrides);
    }

    public function test_portal_creates_flow_and_phone_downloads_it(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/ussd-flows/create')->assertOk()->assertSee('Load merchant example');
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm())
            ->assertRedirect('/portal/ussd-flows?company=telesom');
        $this->actingAs($admin)->get('/portal/ussd-flows')->assertOk()->assertSee('Merchant payment');

        $res = $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk();
        $flow = $res->json('flows.0');
        $this->assertSame('merchant', $flow['key']);
        $this->assertSame([
            ['type' => 'dial', 'value' => '*805*{RECIPIENT}*{AMOUNT}*{PIN2}#'],
            ['type' => 'pin1', 'value' => null],
        ], $flow['steps']);
        $this->assertTrue($flow['needs_recipient']);
        $this->assertTrue($flow['needs_pin2']);
        $this->assertSame(['ayaad u dirtay'], $flow['success_words']);
        $this->assertSame(UssdFlow::catalogVersion(), $res->json('version'));
    }

    public function test_bank_transfer_flow_uses_the_saved_bank_pin(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/ussd-flows/create')->assertOk()->assertSee('Load bank transfer example');
        $this->actingAs($admin)->post('/portal/ussd-flows', [
            'key' => 'bank-transfer',
            'name' => 'Bank transfer',
            'pin2_label' => 'Bank PIN',
            'is_active' => '1',
            'steps' => [
                ['type' => 'dial', 'value' => '*800#'],
                ['type' => 'pin1', 'value' => ''],
                ['type' => 'input', 'value' => '5'],
                ['type' => 'input', 'value' => '2'],
                ['type' => 'input', 'value' => '{AMOUNT}'],
                ['type' => 'confirm', 'value' => ''],
                ['type' => 'input', 'value' => '{BANK_PIN}'],
                ['type' => 'confirm', 'value' => ''],
            ],
        ])->assertSessionHasNoErrors()->assertRedirect('/portal/ussd-flows?company=telesom');

        $flow = $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk()->json('flows.0');
        $this->assertSame('bank-transfer', $flow['key']);
        // {BANK_PIN} is the app's saved Bank PIN — its own PIN, no longer an alias of the Admin PIN.
        $this->assertSame(['type' => 'input', 'value' => '{BANK_PIN}'], $flow['steps'][6]);
        $this->assertTrue($flow['needs_bank_pin']);
        $this->assertFalse($flow['needs_pin2']);
        $this->assertFalse($flow['needs_recipient']);
        // Saved as typed, so the admin sees {BANK_PIN} when editing.
        $this->assertSame('{BANK_PIN}', UssdFlow::query()->where('key', 'bank-transfer')->first()->steps[6]['value']);
    }

    public function test_bank_pin_works_inside_a_dial_code_too(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'steps' => [
                ['type' => 'dial', 'value' => '*805*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#'],
                ['type' => 'pin1', 'value' => ''],
            ],
        ]))->assertSessionHasNoErrors();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'key' => 'typo',
            'steps' => [
                ['type' => 'dial', 'value' => '*805*{AMOUNT}*{BANKPIN}#'],
                ['type' => 'pin1', 'value' => ''],
            ],
        ]))->assertSessionHasErrors('steps.0.value');
    }

    public function test_api_needs_token_and_hides_inactive_flows(): void
    {
        $this->getJson('/api/v1/ussd-flows')->assertStatus(401);
        UssdFlow::query()->create([
            'key' => 'off', 'name' => 'Off', 'is_active' => false,
            'steps' => [['type' => 'dial', 'value' => '*1*{AMOUNT}#'], ['type' => 'pin1', 'value' => null]],
        ]);
        $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk()->assertJsonCount(0, 'flows');
    }

    public function test_heartbeat_reports_flows_version_that_changes_on_edit(): void
    {
        $token = $this->token();
        $beat = fn () => $this->withToken($token)->postJson('/api/v1/device/heartbeat', [
            'device_id' => 'dev-1', 'monitor_running' => true,
        ])->assertOk()->json('flows_version');
        $before = $beat();
        $flow = UssdFlow::query()->create([
            'key' => 'merchant', 'name' => 'Merchant', 'is_active' => true,
            'steps' => [['type' => 'dial', 'value' => '*805*{AMOUNT}#'], ['type' => 'pin1', 'value' => null]],
        ]);
        $after = $beat();
        $this->assertNotSame($before, $after);
        $flow->update(['name' => 'Merchant 2']);
        $this->assertNotSame($after, $beat());
    }

    public function test_rejects_unsafe_flows(): void
    {
        $admin = User::factory()->create();
        $post = fn (array $o) => $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm($o));

        $post(['steps' => [['type' => 'pin1'], ['type' => 'dial', 'value' => '*805*{AMOUNT}#']]])
            ->assertSessionHasErrors(['steps.0.type', 'steps.1.type']);
        $post(['steps' => [['type' => 'dial', 'value' => '*805*{AMOUNT}#'], ['type' => 'input', 'value' => '1']]])
            ->assertSessionHasErrors('steps.1.type');
        $post(['steps' => [['type' => 'dial', 'value' => '*805*{MONEY}#'], ['type' => 'pin1']]])
            ->assertSessionHasErrors('steps.0.value');
        $post(['steps' => [['type' => 'dial', 'value' => '*805*1#'], ['type' => 'pin1']]])
            ->assertSessionHasErrors('steps');
        $post(['sms_words' => 'u sariftay'])->assertSessionHasErrors('sms_words');
        $post(['key' => 'phone'])->assertSessionHasErrors('key');
        $this->assertSame(0, UssdFlow::query()->count());
    }

    public function test_edit_keeps_key(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm());
        $flow = UssdFlow::query()->firstOrFail();
        $this->actingAs($admin)->get("/portal/ussd-flows/{$flow->id}/edit")->assertOk()->assertSee('merchant');
        $this->actingAs($admin)->put("/portal/ussd-flows/{$flow->id}", $this->merchantForm(['key' => 'other', 'name' => 'Pay']))
            ->assertRedirect('/portal/ussd-flows?company=telesom');
        $flow->refresh();
        $this->assertSame('merchant', $flow->key);
        $this->assertSame('Pay', $flow->name);
    }

    public function test_sms_channels_reach_the_phone(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'sms_channels' => [
                ['sender' => 'eDahab-USD', 'format' => 'Waxaad lacag dhan   {AMOUNT} Dollar u sarriftay {RECIPIENT}', 'currency' => 'USD'],
                ['sender' => '', 'format' => '', 'currency' => 'USD'],
                ['sender' => 'eDahab-SHL', 'format' => 'Waxaad lacag dhan {ANY} Shilling oo u dhiganta {AMOUNT} Dollar', 'currency' => 'SLSH'],
            ],
        ]))->assertSessionHasNoErrors();

        $flow = $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk()->json('flows.0');
        $this->assertSame([
            ['sender' => 'eDahab-USD', 'format' => 'Waxaad lacag dhan {AMOUNT} Dollar u sarriftay {RECIPIENT}', 'currency' => 'USD'],
            ['sender' => 'eDahab-SHL', 'format' => 'Waxaad lacag dhan {ANY} Shilling oo u dhiganta {AMOUNT} Dollar', 'currency' => 'SLSH'],
        ], $flow['sms_channels']);
    }

    public function test_rejects_bad_sms_channels(): void
    {
        $admin = User::factory()->create();
        $post = fn (array $c) => $this->actingAs($admin)->post('/portal/ussd-flows',
            $this->merchantForm(['sms_channels' => [array_merge(['sender' => '898', 'format' => 'Waxaad ${AMOUNT} u sariftay', 'currency' => 'USD'], $c)]]));

        $post(['sender' => '+252 63/x'])->assertSessionHasErrors('sms_channels.0.sender');
        $post(['sender' => ''])->assertSessionHasErrors('sms_channels.0.sender');
        $post(['format' => ''])->assertSessionHasErrors('sms_channels.0.format');
        $post(['format' => 'Waxaad u sariftay {RECIPIENT}'])->assertSessionHasErrors('sms_channels.0.format');
        $post(['format' => 'Waxaad ${AMOUNT} u sariftay {MONEY}'])->assertSessionHasErrors('sms_channels.0.format');
        $post(['format' => '${AMOUNT} ayaad u dirtay {RECIPIENT}'])->assertSessionHasErrors('sms_channels.0.format');
        $post(['format' => 'Waxaad ${AMOUNT} ku shubtey bank account'])->assertSessionHasErrors('sms_channels.0.format');
        $post(['currency' => 'EUR'])->assertSessionHasErrors('sms_channels.0.currency');
        $this->assertSame(0, UssdFlow::query()->count());
    }

    public function test_company_defaults_are_valid_and_new_form_offers_both(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/ussd-flows/create')->assertOk()
            ->assertSee('Telesom (ZAAD)')->assertSee('Somtel (eDahab)')->assertSee('eDahab-SHL')->assertSee('*340*1#');

        foreach (['telesom', 'somtel'] as $i => $company) {
            $d = \App\Http\Controllers\Portal\UssdFlowController::companyDefaults($company);
            $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm(array_merge($d, ['key' => "flow$i"])))
                ->assertSessionHasNoErrors();
            $this->assertSame($d['sms_channels'], UssdFlow::query()->where('key', "flow$i")->firstOrFail()->sms_channels);
        }
    }

    public function test_telesom_flow_has_its_own_long_balance_check_without_formats(): void
    {
        $admin = User::factory()->create();
        // Telesom may leave formats empty — the app's built-in ZAAD reader reads the screen.
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'company' => 'telesom', 'balance_mode' => 'long',
            'balance_steps' => [['type' => 'dial', 'value' => '*800#'], ['type' => 'pin1'], ['type' => 'input', 'value' => '1']],
            'min_transfer' => '0.50',
        ]))->assertSessionHasNoErrors();

        $flow = $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk()->json('flows.0');
        $this->assertSame('telesom', $flow['company']);
        $this->assertSame("*800#\n{PIN}\n1", $flow['balance_code']);
        $this->assertSame([], $flow['balance_formats']);
        $this->assertSame('ok', $flow['balance_finish']);

        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm(['key' => 'x2', 'company' => 'mtn']))
            ->assertSessionHasErrors('company');
    }

    public function test_spaces_in_dial_code_are_removed(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'steps' => [['type' => 'dial', 'value' => '*113*{RECIPIENT} *{AMOUNT}#'], ['type' => 'pin1', 'value' => '']],
        ]))->assertSessionHasNoErrors();
        $this->assertSame('*113*{RECIPIENT}*{AMOUNT}#', UssdFlow::query()->firstOrFail()->steps[0]['value']);
    }

    public function test_balance_check_reaches_the_phone(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->get('/portal/ussd-flows/create')->assertOk()->assertSee('*340*1#');
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'company' => 'somtel',
            'balance_code' => '*340 *1#',
            'balance_formats' => "Dollar: \${BALANCE}\n\nHadhaagaaga waa : {BALANCE} Dollar",
            'min_transfer' => '0.10',
        ]))->assertSessionHasNoErrors();

        $flow = $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk()->json('flows.0');
        $this->assertSame('*340*1#', $flow['balance_code']);
        $this->assertSame(['Dollar: ${BALANCE}', 'Hadhaagaaga waa : {BALANCE} Dollar'], $flow['balance_formats']);
        $this->assertSame('0.10', $flow['min_transfer']);
    }

    public function test_rejects_bad_balance_check(): void
    {
        $admin = User::factory()->create();
        $post = fn (array $o) => $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm(array_merge(['company' => 'somtel'], $o)));

        $post(['balance_code' => '340'])->assertSessionHasErrors('balance_code');
        $post(['balance_code' => '*340*1#', 'balance_formats' => ''])->assertSessionHasErrors('balance_formats');
        $post(['balance_formats' => 'Dollar: $'])->assertSessionHasErrors('balance_formats');
        $post(['balance_formats' => 'Dollar: {AMOUNT}'])->assertSessionHasErrors('balance_formats');
        $post(['min_transfer' => '0'])->assertSessionHasErrors('min_transfer');
        $this->assertSame(0, UssdFlow::query()->count());
    }

    public function test_flow_list_has_a_tab_per_company(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm(['key' => 'zaad-pay', 'name' => 'Zaad pay']))
            ->assertRedirect('/portal/ussd-flows?company=telesom');
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm(array_merge(
            \App\Http\Controllers\Portal\UssdFlowController::companyDefaults('somtel'),
            ['key' => 'edahab-pay', 'name' => 'Edahab pay'],
        )))->assertRedirect('/portal/ussd-flows?company=somtel');

        // Clear the “Flow … saved” banner of the last save, so the lists are compared on their own.
        $this->actingAs($admin)->get('/portal/ussd-flows');
        $this->actingAs($admin)->get('/portal/ussd-flows')->assertOk()
            ->assertSee('Somtel (eDahab)')->assertSee('Zaad pay')->assertDontSee('Edahab pay');
        $this->actingAs($admin)->get('/portal/ussd-flows?company=somtel')->assertOk()
            ->assertSee('Edahab pay')->assertDontSee('Zaad pay')->assertSee('company=somtel', false);
        // A new flow opened from the Somtel tab starts as Somtel.
        $this->actingAs($admin)->get('/portal/ussd-flows/create?company=somtel')->assertOk()->assertSee('*340*1#');
    }

    public function test_pin_step_types_and_admin_or_bank_not_both(): void
    {
        $this->assertSame('Service PIN (wallet PIN)', UssdFlow::STEP_TYPES['pin1']);
        $this->assertSame('Admin PIN', UssdFlow::STEP_TYPES['pin2']);
        $this->assertSame('Bank PIN', UssdFlow::STEP_TYPES['bank_pin']);

        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'key' => 'bankpin', 'steps' => [['type' => 'dial', 'value' => '*113*{AMOUNT}#'], ['type' => 'bank_pin', 'value' => '']],
        ]))->assertSessionHasNoErrors();
        $flow = $this->withToken($this->token())->getJson('/api/v1/ussd-flows')->assertOk()->json('flows.0');
        $this->assertSame('bank_pin', $flow['steps'][1]['type']);
        $this->assertTrue($flow['needs_bank_pin']);

        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'key' => 'both', 'steps' => [['type' => 'dial', 'value' => '*113*{AMOUNT}*{PIN2}#'], ['type' => 'bank_pin', 'value' => '']],
        ]))->assertSessionHasErrors('steps');
    }

    public function test_long_balance_check_steps_reach_the_phone(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'company' => 'somtel',
            'balance_mode' => 'long',
            'balance_steps' => [
                ['type' => 'dial', 'value' => '*111#'],
                ['type' => 'input', 'value' => '1'],
                ['type' => 'input', 'value' => '2'],
                ['type' => 'pin1', 'value' => ''],
            ],
            'balance_formats' => 'Dollar: ${BALANCE}',
        ]))->assertSessionHasNoErrors();
        $flow = \App\Models\UssdFlow::where('key', 'merchant')->first()->toApi();
        $this->assertSame('long', $flow['balance_mode']);
        $this->assertSame("*111#\n1\n2\n{PIN}", $flow['balance_code']);
        $this->assertSame('ok', $flow['balance_finish']);
    }

    public function test_short_balance_code_may_carry_the_pin_and_long_needs_one_pin(): void
    {
        $admin = User::factory()->create();
        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'company' => 'somtel', 'balance_mode' => 'short',
            'balance_code' => '*340*1*{PIN}#', 'balance_formats' => 'Dollar: ${BALANCE}',
        ]))->assertSessionHasNoErrors();
        $flow = \App\Models\UssdFlow::where('key', 'merchant')->first()->toApi();
        $this->assertSame('*340*1*{PIN}#', $flow['balance_code']);
        $this->assertSame('cancel', $flow['balance_finish']);

        $this->actingAs($admin)->post('/portal/ussd-flows', $this->merchantForm([
            'key' => 'merchant2', 'company' => 'somtel', 'balance_mode' => 'long',
            'balance_steps' => [['type' => 'dial', 'value' => '*111#'], ['type' => 'input', 'value' => '1']],
            'balance_formats' => 'Dollar: ${BALANCE}',
        ]))->assertSessionHasErrors('balance_steps');
    }

    public function test_short_balance_check_can_have_extra_steps(): void
    {
        $admin = User::factory()->create();
        $form = fn (array $steps, string $key) => $this->merchantForm([
            'key' => $key, 'company' => 'somtel', 'balance_mode' => 'short',
            'balance_steps' => $steps, 'balance_formats' => 'Dollar: ${BALANCE}',
        ]);
        $this->actingAs($admin)->post('/portal/ussd-flows', $form([['type' => 'dial', 'value' => '*340*1#'], ['type' => 'pin1']], 'a1'))
            ->assertSessionHasNoErrors();
        $this->actingAs($admin)->post('/portal/ussd-flows', $form([['type' => 'dial', 'value' => '*340#'], ['type' => 'pin1'], ['type' => 'input', 'value' => '1']], 'a2'))
            ->assertSessionHasNoErrors();
        $a1 = \App\Models\UssdFlow::where('key', 'a1')->first()->toApi();
        $a2 = \App\Models\UssdFlow::where('key', 'a2')->first()->toApi();
        $this->assertSame('*340*1#', $a1['balance_code']);
        $this->assertSame("*340#\n{PIN}\n1", $a2['balance_code']);
        $this->assertSame('cancel', $a2['balance_finish']);
    }
}
