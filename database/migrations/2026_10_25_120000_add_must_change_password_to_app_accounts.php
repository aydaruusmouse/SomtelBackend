<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::table('app_accounts', function (Blueprint $table) {
            // Set when the portal sets a password; the app asks the user for their own on next sign-in.
            // Existing accounts already signed in with theirs, so they start false.
            $table->boolean('must_change_password')->default(false);
        });
    }

    public function down(): void
    {
        Schema::table('app_accounts', function (Blueprint $table) {
            $table->dropColumn('must_change_password');
        });
    }
};
