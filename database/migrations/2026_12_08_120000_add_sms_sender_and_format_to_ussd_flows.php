<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            // Receipt SMS channels: [{"sender":"eDahab-USD","format":"${AMOUNT} ayaad u dirtay {RECIPIENT}","currency":"USD"}, …]
            // The phone accepts a receipt only from a listed sender whose SMS matches that sender's format.
            $table->json('sms_channels')->nullable()->after('sms_words');
        });
    }

    public function down(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            $table->dropColumn('sms_channels');
        });
    }
};
