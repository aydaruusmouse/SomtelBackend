<?php

namespace Database\Seeders;

use App\Models\UssdFlow;
use Illuminate\Database\Seeder;

/**
 * Somtel (eDahab) long menu flows. Re-running never overwrites a flow the admin already edited.
 *   Balance:  *111# -> 1 (Dollar) -> 2 -> Service PIN -> balance screen -> OK
 *   Merchant: *111# -> 1 (Dollar) -> 3 (Lacag u dir wakiil/ganacsade) -> 2 (Lacag u dir meherad)
 *             -> merchant number -> amount -> Service PIN -> confirmation -> Cancel
 */
class SomtelDefaultFlowsSeeder extends Seeder
{
    public function run(): void
    {
        $c = config('ussd_flows.companies.somtel', []);

        UssdFlow::firstOrCreate(['key' => 'somtel-merchant-long'], [
            'company' => 'somtel',
            'name' => 'Merchant payment (long)',
            'description' => '*111# -> 1 Dollar -> 3 Lacag u dir wakiil/ganacsade -> 2 Lacag u dir meherad -> merchant -> amount -> Service PIN -> Cancel.',
            'recipient_label' => 'Merchant number',
            'destination_type' => 'merchant',
            'receipt_formats' => '{AMOUNT} Dollar ayaad u dirtay: {NAME} ({RECIPIENT}) Tix:{TXN} Hadhaagaaga Cusub waa:{BALANCE}',
            'pin2_label' => null,
            'steps' => [
                ['type' => 'dial', 'value' => '*111#'],
                ['type' => 'input', 'value' => '1'],
                ['type' => 'input', 'value' => '3'],
                ['type' => 'input', 'value' => '2'],
                ['type' => 'input', 'value' => '{RECIPIENT}'],
                ['type' => 'input', 'value' => '{AMOUNT}'],
                ['type' => 'pin1', 'value' => ''],
            ],
            'success_words' => "u dirtay\nu sarriftay\nguuleystay",
            'sms_channels' => $c['sms_channels'] ?? [],
            'balance_mode' => 'long',
            'balance_steps' => [
                ['type' => 'dial', 'value' => '*111#'],
                ['type' => 'input', 'value' => '1'],
                ['type' => 'input', 'value' => '2'],
                ['type' => 'pin1', 'value' => ''],
            ],
            'balance_formats' => implode("\n", $c['balance_formats'] ?? []),
            'min_transfer' => $c['min_transfer'] ?? null,
            'is_active' => true,
            'sort_order' => 10,
        ]);
    }
}
