<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // Customers who get every new Nasiye release first.
        Schema::table('app_accounts', function (Blueprint $table) {
            $table->boolean('update_tester')->default(false)->after('must_change_password');
        });

        // Who a release is offered to: testers | everyone | paused. No row = testers (new releases).
        Schema::create('app_release_rollouts', function (Blueprint $table) {
            $table->id();
            $table->unsignedInteger('version_code')->unique();
            $table->string('version_name', 40)->nullable();
            $table->string('mode', 10)->default('testers');
            $table->string('note', 255)->nullable();
            $table->foreignId('updated_by')->nullable()->constrained('users')->nullOnDelete();
            $table->timestamps();
        });

        $now = now();
        if (Schema::hasTable('app_update_pauses')) {
            foreach (DB::table('app_update_pauses')->get() as $p) {
                DB::table('app_release_rollouts')->insert([
                    'version_code' => $p->version_code, 'mode' => 'paused', 'note' => $p->reason,
                    'updated_by' => $p->paused_by, 'created_at' => $p->created_at, 'updated_at' => $now,
                ]);
            }
            Schema::drop('app_update_pauses');
        }

        // 1.4.10 (versionCode 24) was live for everyone before rollouts existed; it stays that way.
        // Later releases (1.4.11+) have no row, so they start with test clients only.
        if (! DB::table('app_release_rollouts')->where('version_code', 24)->exists()) {
            DB::table('app_release_rollouts')->insert([
                'version_code' => 24, 'version_name' => '1.4.10', 'mode' => 'everyone',
                'created_at' => $now, 'updated_at' => $now,
            ]);
        }
    }

    public function down(): void
    {
        Schema::dropIfExists('app_release_rollouts');
        Schema::table('app_accounts', fn (Blueprint $table) => $table->dropColumn('update_tester'));
    }
};
