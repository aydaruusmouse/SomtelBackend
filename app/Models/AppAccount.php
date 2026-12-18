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

    public function payments(): HasMany
    {
        return $this->hasMany(LicensePayment::class);
    }

    /**
     * Payment badge for the portal: paid / partial / due_soon / due / pending / never.
     *
     * @return array{key:string, label:string, sub:?string}
     */
    public function paymentState(BillingSetting $settings): array
    {
        $payments = $this->relationLoaded('payments') ? $this->payments : $this->payments()->get();
        $approved = $payments->where('status', LicensePayment::APPROVED)->sortByDesc(fn ($p) => $p->paid_at ?? $p->decided_at ?? $p->created_at);
        $last = $approved->first();
        $lastLine = $last
            ? '$'.number_format((float) $last->amount, 2).' · '.($last->channel_name ?: 'App').' · '.($last->paid_at ?? $last->decided_at ?? $last->created_at)->format('d M')
            : null;

        if ($payments->contains('status', LicensePayment::PENDING)) {
            return ['key' => 'pending', 'label' => 'Pending approval', 'sub' => $lastLine];
        }
        if ($last && $last->isPartial()) {
            return ['key' => 'partial', 'label' => 'Partial · $'.number_format($last->balanceDue(), 2).' due', 'sub' => $lastLine];
        }

        $expires = $this->primaryLicense()?->expires_at;
        if ($expires === null) {
            return $last ? ['key' => 'paid', 'label' => 'Paid', 'sub' => $lastLine] : ['key' => 'never', 'label' => 'Never paid', 'sub' => null];
        }
        if ($expires->isPast()) {
            $days = (int) $expires->diffInDays(now());

            return ['key' => 'due', 'label' => 'Due · expired '.($days < 1 ? 'today' : $days.' day'.($days === 1 ? '' : 's').' ago'), 'sub' => $lastLine];
        }
        if ($expires->lte(now()->addDays(max(1, (int) $settings->reminder_days_before)))) {
            $days = max(0, (int) ceil(now()->diffInHours($expires) / 24));

            return ['key' => 'due_soon', 'label' => 'Due soon · '.$days.' day'.($days === 1 ? '' : 's'), 'sub' => $lastLine];
        }

        return $last
            ? ['key' => 'paid', 'label' => 'Paid · until '.$expires->format('d M'), 'sub' => $lastLine]
            : ['key' => 'never', 'label' => 'Never paid · until '.$expires->format('d M'), 'sub' => null];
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
