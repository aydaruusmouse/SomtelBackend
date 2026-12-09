<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // Latest heartbeat per phone (portal "Devices" page). One row per account + device, overwritten.
        Schema::create('device_statuses', function (Blueprint $table) {
            $table->id();
            $table->foreignId('app_account_id')->constrained('app_accounts')->cascadeOnDelete();
            $table->string('device_id', 128);
            $table->string('app_version', 32)->nullable();
            $table->unsignedInteger('app_version_code')->nullable();
            $table->boolean('monitor_running')->default(false);
            $table->string('mode', 8)->nullable();
            $table->boolean('accessibility_enabled')->default(false);
            $table->boolean('ussd_busy')->default(false);
            $table->unsignedTinyInteger('battery_pct')->nullable();
            $table->boolean('charging')->nullable();
            $table->decimal('last_balance', 16, 2)->nullable();
            $table->timestamp('last_balance_at')->nullable();
            $table->decimal('last_transfer_amount', 16, 2)->nullable();
            $table->timestamp('last_transfer_at')->nullable();
            $table->string('last_transfer_status', 16)->nullable();
            $table->unsignedInteger('unconfirmed_count')->default(0);
            $table->unsignedInteger('today_deposits')->default(0);
            $table->unsignedInteger('today_sent')->default(0);
            $table->decimal('today_sent_sum', 16, 2)->default(0);
            $table->unsignedInteger('today_failed')->default(0);
            $table->unsignedInteger('today_unconfirmed')->default(0);
            $table->string('last_error', 255)->nullable();
            $table->timestamp('last_error_at')->nullable();
            $table->timestamp('last_seen_at')->nullable();
            $table->timestamps();

            $table->unique(['app_account_id', 'device_id']);
            $table->index('last_seen_at');
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('device_statuses');
    }
};
