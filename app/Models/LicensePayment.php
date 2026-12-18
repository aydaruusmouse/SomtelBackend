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

    public const SOURCE_APP = 'app';
    public const SOURCE_MANUAL = 'manual';

    /** How a manual payment was made. */
    public const METHODS = ['Cash', 'ZAAD', 'eDahab', 'Bank', 'Other'];

    protected $fillable = [
        'license_id', 'app_account_id', 'license_plan_id', 'payment_channel_id',
        'plan_name', 'days', 'amount', 'currency', 'channel_name',
        'reference', 'payer_phone', 'device_id', 'status', 'admin_note', 'decided_at', 'extended_to',
        'source', 'list_price', 'discount', 'paid_at', 'extends_license', 'recorded_by',
    ];

    protected function casts(): array
    {
        return [
            'days' => 'integer',
            'amount' => 'decimal:2',
            'list_price' => 'decimal:2',
            'discount' => 'decimal:2',
            'paid_at' => 'datetime',
            'extends_license' => 'boolean',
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

    public function recordedBy(): BelongsTo
    {
        return $this->belongsTo(User::class, 'recorded_by');
    }

    public function isManual(): bool
    {
        return $this->source === self::SOURCE_MANUAL;
    }

    /** What the customer owed for this payment: list price minus discount (null when unknown). */
    public function amountDue(): ?float
    {
        if ($this->list_price === null) {
            return null;
        }

        return max(0, round((float) $this->list_price - (float) $this->discount, 2));
    }

    /** Still unpaid on this payment (0 when paid in full or unknown). */
    public function balanceDue(): float
    {
        $due = $this->amountDue();

        return $due === null ? 0.0 : max(0, round($due - (float) $this->amount, 2));
    }

    public function isPartial(): bool
    {
        return $this->status === self::APPROVED && $this->balanceDue() > 0;
    }

    /**
     * A payment an admin took by hand (cash, ZAAD…): saved as approved. With $extend the plan's
     * days are added to the license (from its end when still running, else from today).
     *
     * @param  array{license_id:int, app_account_id:int, license_plan_id:?int, plan_name:string, days:int,
     *   list_price:?float, discount:float, amount:float, currency:string, method:string, reference:?string,
     *   paid_at:\Carbon\CarbonInterface, note:?string}  $d
     */
    public static function recordManual(array $d, bool $extend, ?int $adminId): self
    {
        return DB::transaction(function () use ($d, $extend, $adminId) {
            $to = null;
            if ($extend) {
                /** @var License $license */
                $license = License::query()->lockForUpdate()->findOrFail($d['license_id']);
                $from = ($license->expires_at !== null && $license->expires_at->isFuture()) ? $license->expires_at : now();
                $to = $from->copy()->addDays($d['days']);
                $license->update(['expires_at' => $to, 'revoked_at' => null]);
            }

            return self::query()->create([
                'license_id' => $d['license_id'],
                'app_account_id' => $d['app_account_id'],
                'license_plan_id' => $d['license_plan_id'],
                'plan_name' => $d['plan_name'],
                'days' => $d['days'],
                'amount' => $d['amount'],
                'list_price' => $d['list_price'],
                'discount' => $d['discount'],
                'currency' => $d['currency'],
                'channel_name' => $d['method'],
                'reference' => (string) ($d['reference'] ?? ''),
                'status' => self::APPROVED,
                'source' => self::SOURCE_MANUAL,
                'paid_at' => $d['paid_at'],
                'extends_license' => $extend,
                'recorded_by' => $adminId,
                'admin_note' => $d['note'],
                'decided_at' => now(),
                'extended_to' => $to,
            ]);
        });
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
