<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // Transfers / errors / monitor start-stop sent with heartbeats (queued on the phone while offline).
        Schema::create('device_events', function (Blueprint $table) {
            $table->id();
            $table->foreignId('app_account_id')->constrained('app_accounts')->cascadeOnDelete();
            $table->string('device_id', 128);
            // Phone-side id: the same event re-sent after a lost response is stored once.
            $table->string('client_event_id', 64);
            $table->string('type', 24);
            $table->decimal('amount', 16, 2)->nullable();
            $table->string('status', 16)->nullable();
            $table->string('message', 255)->nullable();
            $table->dateTime('occurred_at');
            $table->dateTime('received_at');

            $table->unique(['app_account_id', 'device_id', 'client_event_id']);
            $table->index(['app_account_id', 'device_id', 'occurred_at']);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('device_events');
    }
};
