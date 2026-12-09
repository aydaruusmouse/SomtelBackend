<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        // Transfer flows built on the portal ("USSD flows") and downloaded by every phone.
        Schema::create('ussd_flows', function (Blueprint $table) {
            $table->id();
            // Stable id the phone stores as its chosen transfer method — never changed after create.
            $table->string('key', 40)->unique();
            $table->string('name', 60);
            $table->string('description', 255)->nullable();
            // [{"type":"dial|pin1|pin2|input|confirm","value":"…"}]
            $table->json('steps');
            $table->string('recipient_label', 40)->nullable();
            $table->string('pin2_label', 40)->nullable();
            // One phrase per line, matched case-insensitively.
            $table->text('success_words')->nullable();
            $table->text('failure_words')->nullable();
            $table->text('sms_words')->nullable();
            $table->boolean('is_active')->default(true);
            $table->unsignedInteger('sort_order')->default(0);
            $table->timestamps();
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('ussd_flows');
    }
};
