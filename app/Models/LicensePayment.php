<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Support\Facades\DB;

class LicensePayment extends Model
{
    public const PENDING = 'pending';
    public const APPROVED = 'approved';
    public const REJECTED = 'rejected';

    protected $fillable = [
        'license_id', 'app_account_id', 'license_plan_id', 'payment_channel_id',
        'plan_name', 'days', 'amount', 'currency', 'channel_name',
        'reference', 'payer_phone', 'device_id', 'status', 'admin_note', 'decided_at', 'extended_to',
    ];

    protected function casts(): array
    {
        return [
            'days' => 'integer',
            'amount' => 'decimal:2',
            'decided_at' => 'datetime',
            'extended_to' => 'datetime',
        ];
    }

    public function license(): BelongsTo
    {
        return $this->belongsTo(License::class);
    }

    public function appAccount(): BelongsTo
    {
        return $this->belongsTo(AppAccount::class);
    }

    /**
     * Adds the plan's days to the license: from its current end when still running, from today
     * when it already ended. A revoked license is reactivated (the customer paid).
     */
    public function approve(?string $note = null): void
    {
        DB::transaction(function () use ($note) {
            $payment = self::query()->lockForUpdate()->findOrFail($this->id);
            if ($payment->status !== self::PENDING) {
                return;
            }
            /** @var License $license */
            $license = License::query()->lockForUpdate()->findOrFail($payment->license_id);
            $from = ($license->expires_at !== null && $license->expires_at->isFuture()) ? $license->expires_at : now();
            $to = $from->copy()->addDays($payment->days);
            $license->update(['expires_at' => $to, 'revoked_at' => null]);
            $payment->update([
                'status' => self::APPROVED,
                'admin_note' => $note,
                'decided_at' => now(),
                'extended_to' => $to,
            ]);
        });
        $this->refresh();
    }

    public function reject(?string $note = null): void
    {
        if ($this->status !== self::PENDING) {
            return;
        }
        $this->update(['status' => self::REJECTED, 'admin_note' => $note, 'decided_at' => now()]);
    }

    public function toApi(): array
    {
        return [
            'id' => $this->id,
            'plan' => $this->plan_name,
            'days' => $this->days,
            'amount' => (string) $this->amount,
            'currency' => $this->currency,
            'channel' => $this->channel_name,
            'reference' => $this->reference,
            'status' => $this->status,
            'note' => $this->admin_note,
            'created_at' => $this->created_at?->toIso8601String(),
            'extended_to' => $this->extended_to?->toIso8601String(),
        ];
    }
}
