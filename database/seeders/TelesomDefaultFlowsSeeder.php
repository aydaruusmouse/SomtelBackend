<?php

namespace Database\Seeders;

use App\Models\UssdFlow;
use Illuminate\Database\Seeder;

/**
 * The three Telesom (ZAAD) transfer methods as editable portal flows. Balance check for all of them is
 * the app's built-in Telesom one: *800# -> Service PIN -> "1" (Itus Hadhaaga), $0.50 minimum.
 * Re-running never overwrites a flow the admin already edited (matched by key).
 */
class TelesomDefaultFlowsSeeder extends Seeder
{
    public function run(): void
    {
        $channels = config('ussd_flows.companies.telesom.sms_channels', []);
        $balance = 'Balance check: *800# -> Service PIN -> 1 (Itus Hadhaaga). ';

        $flows = [
            [
                'key' => 'telesom-bank',
                'destination_type' => 'bank',
                'name' => 'Bank transfer (long)',
                'description' => $balance.'Transfer: *800# -> Service PIN -> 5 -> 2 -> amount -> 1 -> Bank PIN -> 1.',
                'recipient_label' => null,
                'pin2_label' => null,
                'steps' => [
                    ['type' => 'dial', 'value' => '*800#'],
                    ['type' => 'pin1', 'value' => ''],
                    ['type' => 'input', 'value' => '5'],
                    ['type' => 'input', 'value' => '2'],
                    ['type' => 'input', 'value' => '{AMOUNT}'],
                    ['type' => 'confirm', 'value' => ''],
                    ['type' => 'bank_pin', 'value' => ''],
                    ['type' => 'confirm', 'value' => ''],
                ],
                'sort_order' => 1,
            ],
            [
                'key' => 'telesom-phone',
                'destination_type' => 'phone',
                'name' => 'Phone number transfer (short)',
                'description' => $balance.'Transfer: *806*number*amount*Bank PIN# -> Service PIN.',
                'recipient_label' => 'Phone number',
                'pin2_label' => null,
                'steps' => [
                    ['type' => 'dial', 'value' => '*806*{RECIPIENT}*{AMOUNT}*{BANK_PIN}#'],
                    ['type' => 'pin1', 'value' => ''],
                ],
                'sort_order' => 2,
            ],
            [
                'key' => 'telesom-merchant',
                'destination_type' => 'merchant',
                'name' => 'Merchant payment (short)',
                'description' => $balance.'Transfer: *805*merchant*amount*Admin PIN# -> Service PIN.',
                'recipient_label' => 'Merchant number',
                'pin2_label' => 'Admin PIN',
                'steps' => [
                    ['type' => 'dial', 'value' => '*805*{RECIPIENT}*{AMOUNT}*{PIN2}#'],
                    ['type' => 'pin1', 'value' => ''],
                ],
                'sort_order' => 3,
            ],
        ];

        foreach ($flows as $f) {
            UssdFlow::firstOrCreate(['key' => $f['key']], $f + [
                'company' => 'telesom',
                'success_words' => "ayaad u dirtay\nu sariftay",
                'sms_channels' => $channels,
                // Long balance check: *800# -> Service PIN -> 1 -> balance screen -> OK.
                'balance_mode' => 'long',
                'balance_steps' => [
                    ['type' => 'dial', 'value' => '*800#'],
                    ['type' => 'pin1', 'value' => ''],
                    ['type' => 'input', 'value' => '1'],
                ],
                'min_transfer' => '0.50',
                'is_active' => true,
            ]);
        }
    }
}
