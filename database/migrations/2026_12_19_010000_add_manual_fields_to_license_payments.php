<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    /** Payments an admin records by hand: list price, discount, what was due, who recorded it. */
    public function up(): void
    {
        Schema::table('license_payments', function (Blueprint $table) {
            $table->string('source', 16)->default('app')->after('status'); // app | manual
            $table->decimal('list_price', 10, 2)->nullable()->after('amount');
            $table->decimal('discount', 10, 2)->default(0)->after('list_price');
            $table->dateTime('paid_at')->nullable()->after('discount');
            $table->boolean('extends_license')->default(true)->after('paid_at');
            $table->foreignId('recorded_by')->nullable()->after('extends_license')->constrained('users')->nullOnDelete();
        });
    }

    public function down(): void
    {
        Schema::table('license_payments', function (Blueprint $table) {
            $table->dropConstrainedForeignId('recorded_by');
            $table->dropColumn(['source', 'list_price', 'discount', 'paid_at', 'extends_license']);
        });
    }
};
