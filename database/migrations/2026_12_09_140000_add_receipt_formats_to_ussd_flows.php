<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            // Where the money goes: merchant, phone or bank — shown on the app's Activity card.
            $table->string('destination_type', 10)->nullable()->after('recipient_label');
            // Success message templates, one per line, read from the transfer's last screen or the SMS after it:
            // {AMOUNT} {NAME} (receiver) {RECIPIENT} (number) {TXN} {BALANCE} {ANY}.
            $table->text('receipt_formats')->nullable()->after('success_words');
        });
    }

    public function down(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            $table->dropColumn(['destination_type', 'receipt_formats']);
        });
    }
};
