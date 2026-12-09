<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // What a customer can buy: N days for a price.
        Schema::create('license_plans', function (Blueprint $table) {
            $table->id();
            $table->string('name', 80);
            $table->unsignedInteger('days');
            $table->decimal('price', 10, 2);
            $table->string('currency', 8)->default('USD');
            $table->boolean('is_active')->default(true);
            $table->unsignedInteger('sort')->default(0);
            $table->timestamps();
        });

        // Where the customer sends the money (e.g. eDahab merchant 723213).
        Schema::create('payment_channels', function (Blueprint $table) {
            $table->id();
            $table->string('name', 80);
            $table->string('company', 32)->nullable();
            $table->string('account_number', 64);
            $table->string('account_name', 120)->nullable();
            $table->text('instructions')->nullable();
            $table->boolean('is_active')->default(true);
            $table->unsignedInteger('sort')->default(0);
            $table->timestamps();
        });

        // "I paid": submitted from the app, approved or rejected on the portal.
        Schema::create('license_payments', function (Blueprint $table) {
            $table->id();
            $table->foreignId('license_id')->constrained()->cascadeOnDelete();
            $table->foreignId('app_account_id')->nullable()->constrained()->nullOnDelete();
            $table->foreignId('license_plan_id')->nullable()->constrained()->nullOnDelete();
            $table->foreignId('payment_channel_id')->nullable()->constrained()->nullOnDelete();
            $table->string('plan_name', 80);
            $table->unsignedInteger('days');
            $table->decimal('amount', 10, 2);
            $table->string('currency', 8)->default('USD');
            $table->string('channel_name', 80)->nullable();
            $table->string('reference', 120);
            $table->string('payer_phone', 32)->nullable();
            $table->string('device_id', 128)->nullable();
            $table->string('status', 16)->default('pending'); // pending | approved | rejected
            $table->string('admin_note', 255)->nullable();
            $table->timestamp('decided_at')->nullable();
            $table->timestamp('extended_to')->nullable();
            $table->timestamps();
            $table->unique(['payment_channel_id', 'reference']);
            $table->index(['status', 'created_at']);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('license_payments');
        Schema::dropIfExists('payment_channels');
        Schema::dropIfExists('license_plans');
    }
};
