<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    /** Warning / error log lines the app uploads with its heartbeat (kept 14 days). */
    public function up(): void
    {
        Schema::create('device_logs', function (Blueprint $table) {
            $table->id();
            $table->foreignId('app_account_id')->constrained('app_accounts')->cascadeOnDelete();
            $table->string('device_id', 128);
            $table->string('level', 1);
            $table->string('tag', 32)->nullable();
            $table->string('message', 500);
            $table->timestamp('logged_at');
            $table->timestamp('received_at');
            $table->index(['app_account_id', 'device_id', 'logged_at']);
            $table->index('logged_at');
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('device_logs');
    }
};
