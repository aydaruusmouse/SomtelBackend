<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            // Which wallet company the flow is for (config/ussd_flows.php "companies"): telesom | somtel.
            $table->string('company', 20)->default('telesom')->after('key');
        });
        // Flows saved with their own balance code before this column existed are eDahab (Somtel).
        DB::table('ussd_flows')->whereNotNull('balance_code')->update(['company' => 'somtel']);
    }

    public function down(): void
    {
        Schema::table('ussd_flows', function (Blueprint $table) {
            $table->dropColumn('company');
        });
    }
};
