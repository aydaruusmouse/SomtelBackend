<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('app_accounts', function (Blueprint $table) {
            $table->string('last_parsed_balance', 32)->nullable();
            $table->unsignedBigInteger('last_parsed_balance_at_ms')->nullable();
            $table->decimal('last_transfer_amount', 16, 2)->nullable();
            $table->unsignedBigInteger('last_transfer_at_ms')->nullable();
        });
    }

    public function down(): void
    {
        Schema::table('app_accounts', function (Blueprint $table) {
            $table->dropColumn([
                'last_parsed_balance',
                'last_parsed_balance_at_ms',
                'last_transfer_amount',
                'last_transfer_at_ms',
            ]);
        });
    }
};
