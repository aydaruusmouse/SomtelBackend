<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Database\Eloquent\Relations\HasMany;
use Illuminate\Support\Facades\Hash;

class AppAccount extends Model
{
    protected $fillable = [
        'phone',
        'username',
        'exchange_number',
        'password',
        'must_change_password',
        'update_tester',
        'name',
        'agent_id',
        'last_parsed_balance',
        'last_parsed_balance_at_ms',
        'last_transfer_amount',
        'last_transfer_at_ms',
    ];

    protected $hidden = [
        'password',
    ];

    protected function casts(): array
    {
        return [
            'password' => 'hashed',
            'must_change_password' => 'boolean',
            'update_tester' => 'boolean',
            'last_parsed_balance_at_ms' => 'integer',
            'last_transfer_amount' => 'decimal:2',
            'last_transfer_at_ms' => 'integer',
        ];
    }

    public function agent(): BelongsTo
    {
        return $this->belongsTo(Agent::class);
    }

    public function licenses(): HasMany
    {
        return $this->hasMany(License::class, 'app_account_id');
    }

    public function usageMonthly(): HasMany
    {
        return $this->hasMany(AppUsageMonthly::class, 'app_account_id');
    }

    public function primaryLicense(): ?License
    {
        if ($this->relationLoaded('licenses')) {
            return $this->licenses->sortByDesc('id')->first();
        }

        return $this->licenses()->orderByDesc('id')->first();
    }

    /** Digits only, max 15 — must match Android [SecurePrefs.normalizePhoneDigits]. */
    public static function normalizePhone(string $raw): string
    {
        $d = preg_replace('/\D+/', '', $raw) ?? '';
        if (strlen($d) > 15) {
            return substr($d, -15);
        }

        return $d;
    }

    public function verifyPassword(string $plain): bool
    {
        return Hash::check($plain, $this->password);
    }
}
