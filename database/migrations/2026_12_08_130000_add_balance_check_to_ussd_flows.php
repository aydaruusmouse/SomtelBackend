<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            // Balance code for this wallet, e.g. "*340*1#" (eDahab). The PIN is typed into its popup.
            // Empty = the app's own balance code (Telesom *800#).
            $table->string('balance_code', 60)->nullable()->after('sms_channels');
            // One template per line with {BALANCE}, e.g. "Dollar: ${BALANCE}" — read from the balance
            // screen and from the transfer's last screen.
            $table->text('balance_formats')->nullable()->after('balance_code');
            // Send (and send again) while the dollar balance is at least this. Empty = app default ($0.50).
            $table->decimal('min_transfer', 10, 2)->nullable()->after('balance_formats');
        });
    }

    public function down(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            $table->dropColumn(['balance_code', 'balance_formats', 'min_transfer']);
        });
    }
};
