<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    /** Phone maker / model / name / Android version, reported with the heartbeat (app 1.14+). */
    public function up(): void
    {
        Schema::table('device_statuses', function (Blueprint $table) {
            $table->string('device_maker', 64)->nullable()->after('app_version_code');
            $table->string('device_model', 64)->nullable()->after('device_maker');
            $table->string('device_name', 64)->nullable()->after('device_model');
            $table->string('android_version', 16)->nullable()->after('device_name');
        });
    }

    public function down(): void
    {
        Schema::table('device_statuses', function (Blueprint $table) {
            $table->dropColumn(['device_maker', 'device_model', 'device_name', 'android_version']);
        });
    }
};
