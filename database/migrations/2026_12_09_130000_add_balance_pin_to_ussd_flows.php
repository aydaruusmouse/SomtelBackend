<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            // Short balance check: which PIN the popup asks for (pin1 = Service PIN, pin2 = Admin PIN, bank_pin).
            $table->string('balance_pin', 10)->default('pin1')->after('balance_steps');
        });
    }

    public function down(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            $table->dropColumn('balance_pin');
        });
    }
};
