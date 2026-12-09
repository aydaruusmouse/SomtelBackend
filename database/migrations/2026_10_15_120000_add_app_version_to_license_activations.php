<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('license_activations', function (Blueprint $table) {
            // App build last reported by this device (sent with every usage sync).
            $table->string('app_version', 32)->nullable();
            $table->unsignedInteger('app_version_code')->nullable();
            $table->timestamp('app_version_reported_at')->nullable();
        });
    }

    public function down(): void
    {
        Schema::table('license_activations', function (Blueprint $table) {
            $table->dropColumn(['app_version', 'app_version_code', 'app_version_reported_at']);
        });
    }
};
