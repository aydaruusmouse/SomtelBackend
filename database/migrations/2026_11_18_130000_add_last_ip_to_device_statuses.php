<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // Network address of the last heartbeat: lets /updates/latest.json recognise phones on
        // app 1.4.10 and older, whose update check doesn't carry the license token.
        Schema::table('device_statuses', function (Blueprint $table) {
            $table->string('last_ip', 45)->nullable()->after('last_seen_at');
            $table->index('last_ip');
        });
    }

    public function down(): void
    {
        Schema::table('device_statuses', function (Blueprint $table) {
            $table->dropIndex(['last_ip']);
            $table->dropColumn('last_ip');
        });
    }
};
