<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('billing_settings', function (Blueprint $table) {
            $table->id();
            $table->decimal('slsh_rate', 12, 2)->default(8500); // SLSH per $1
            $table->unsignedSmallInteger('grace_days')->default(3);
            $table->unsignedSmallInteger('reminder_days_before')->default(5);
            $table->string('reminder_time', 5)->default('09:00');
            $table->string('support_phone', 32)->nullable();
            $table->timestamps();
        });

        Schema::table('payment_channels', function (Blueprint $table) {
            $table->string('pay_code', 120)->nullable()->after('account_name'); // e.g. *223*{MERCHANT}*{AMOUNT}#
            $table->string('pay_currency', 8)->default('USD')->after('pay_code'); // amount typed in USD or SLSH
        });

        Schema::table('license_payments', function (Blueprint $table) {
            // "Paid from my own number": no transaction ID — the admin matches by phone + amount.
            $table->string('reference', 120)->nullable()->change();
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('billing_settings');
        Schema::table('payment_channels', function (Blueprint $table) {
            $table->dropColumn(['pay_code', 'pay_currency']);
        });
    }
};
