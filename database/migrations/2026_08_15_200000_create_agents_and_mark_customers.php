<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('agents', function (Blueprint $table) {
            $table->id();
            $table->string('name');
            $table->string('phone', 32)->unique();
            $table->string('email')->unique();
            $table->string('password');
            $table->string('code', 16)->unique();
            $table->boolean('is_active')->default(true);
            $table->rememberToken();
            $table->timestamps();
        });

        Schema::table('app_accounts', function (Blueprint $table) {
            $table->foreignId('agent_id')->nullable()->after('name')->constrained('agents')->nullOnDelete();
        });
    }

    public function down(): void
    {
        Schema::table('app_accounts', function (Blueprint $table) {
            $table->dropConstrainedForeignId('agent_id');
        });
        Schema::dropIfExists('agents');
    }
};
