<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            // short = one code (e.g. *340*1#, PIN typed into its popup — or inline as {PIN}), last screen closed with Cancel.
            // long  = menu steps (e.g. *111# -> 1 -> 2 -> Service PIN), last screen closed with OK.
            $table->string('balance_mode', 10)->default('short')->after('balance_code');
            $table->json('balance_steps')->nullable()->after('balance_mode');
        });
    }

    public function down(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            $table->dropColumn(['balance_mode', 'balance_steps']);
        });
    }
};
