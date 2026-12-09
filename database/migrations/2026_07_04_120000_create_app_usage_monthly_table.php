<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('app_usage_monthly', function (Blueprint $table) {
            $table->id();
            $table->foreignId('app_account_id')->constrained('app_accounts')->cascadeOnDelete();
            $table->string('device_id', 128);
            $table->char('period', 7);
            $table->unsignedSmallInteger('days_active')->default(0);
            $table->unsignedInteger('transfer_count')->default(0);
            $table->decimal('transfer_sum', 16, 2)->default(0);
            $table->timestamp('last_synced_at')->nullable();
            $table->timestamps();

            $table->unique(['app_account_id', 'device_id', 'period']);
            $table->index(['app_account_id', 'period']);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('app_usage_monthly');
    }
};
