<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Database\Eloquent\Relations\HasMany;

class License extends Model
{
    protected $fillable = [
        'app_account_id',
        'key_hash',
        'label',
        'max_activations',
        'expires_at',
        'revoked_at',
    ];

    protected function casts(): array
    {
        return [
            'expires_at' => 'datetime',
            'revoked_at' => 'datetime',
        ];
    }

    public function appAccount(): BelongsTo
    {
        return $this->belongsTo(AppAccount::class, 'app_account_id');
    }

    public function activations(): HasMany
    {
        return $this->hasMany(LicenseActivation::class);
    }

    /**
     * The license a phone + password sign-in uses: an active one (latest end first), else the
     * newest non-revoked one. With none, a new account license is created, starting with the
     * default trial (licensing.trial_days; 0 = starts expired until paid or a trial is given).
     */
    public static function accountLicense(AppAccount $account, bool $create = true): ?self
    {
        $all = self::query()->where('app_account_id', $account->id)->whereNull('revoked_at')->get();
        $usable = $all->filter->isUsable()->sortByDesc(fn (self $l) => $l->expires_at?->getTimestamp() ?? PHP_INT_MAX);
        if ($usable->isNotEmpty()) {
            return $usable->first();
        }
        if ($all->isNotEmpty()) {
            return $all->sortByDesc(fn (self $l) => $l->expires_at?->getTimestamp() ?? 0)->first();
        }
        if (! $create) {
            return null;
        }
        $salt = (string) config('licensing.key_salt');
        $key = 'SARIF-'.implode('-', array_map(fn () => strtoupper(\Illuminate\Support\Str::random(4)), range(1, 4)));
        $trialDays = max(0, (int) config('licensing.trial_days', 0));

        return self::query()->create([
            'app_account_id' => $account->id,
            'key_hash' => hash('sha256', $key.$salt),
            'label' => $trialDays > 0 ? 'Trial '.$account->phone : 'Customer '.$account->phone,
            'max_activations' => 1,
            'expires_at' => now()->addDays($trialDays),
        ]);
    }

    /** Adds [days] to the end date, counting from today when it already ended; also un-revokes. */
    public function addDays(int $days): void
    {
        $from = $this->expires_at !== null && $this->expires_at->isFuture() ? $this->expires_at->copy() : now();
        $this->update(['expires_at' => $from->addDays($days), 'revoked_at' => null]);
    }

    public function isRevoked(): bool
    {
        return $this->revoked_at !== null;
    }

    public function isExpired(): bool
    {
        return $this->expires_at !== null && $this->expires_at->isPast();
    }

    public function isUsable(): bool
    {
        return ! $this->isRevoked() && ! $this->isExpired();
    }

    public function statusLabel(): string
    {
        if ($this->isRevoked()) {
            return 'Revoked';
        }
        if ($this->isExpired()) {
            return 'Expired';
        }

        return 'Active';
    }

    /** Signed whole days until expiry; null if the license never expires. */
    public function remainingDays(): ?int
    {
        if ($this->expires_at === null) {
            return null;
        }

        return (int) now()->startOfDay()->diffInDays($this->expires_at->copy()->startOfDay(), false);
    }

    public function remainingDaysLabel(): string
    {
        if ($this->isRevoked()) {
            return '—';
        }
        $days = $this->remainingDays();
        if ($days === null) {
            return 'No expiry';
        }
        if ($days < 0) {
            return 'Expired';
        }
        if ($days === 0) {
            return 'Last day';
        }

        return $days === 1 ? '1 day' : $days.' days';
    }
}
