<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

class DeviceStatus extends Model
{
    /** No heartbeat for this long → offline (the app reports every 3 minutes). */
    public const OFFLINE_AFTER_MINUTES = 10;

    /** An error in the last hour counts as a current problem. */
    public const RECENT_ERROR_MINUTES = 60;

    /** "Galaxy A04e (SM-A042F) · Android 13" — what the phone reported, or "" when unknown. */
    public function phoneLabel(): string
    {
        $model = trim((string) $this->device_model);
        $name = trim((string) $this->device_name);
        $maker = ucfirst(strtolower(trim((string) $this->device_maker)));
        if ($model === '' && $name === '') {
            return '';
        }
        $label = $name !== '' && ! str_contains($name, $model)
            ? $name.($model !== '' ? " ({$model})" : '')
            : trim(($maker !== '' && ! str_starts_with(strtolower($model), strtolower($maker)) ? $maker.' ' : '').$model);

        return $label.($this->android_version ? ' · Android '.$this->android_version : '');
    }

    protected $fillable = [
        'app_account_id',
        'device_id',
        'app_version',
        'app_version_code',
        'device_maker',
        'device_model',
        'device_name',
        'android_version',
        'monitor_running',
        'mode',
        'accessibility_enabled',
        'ussd_busy',
        'battery_pct',
        'charging',
        'last_balance',
        'last_balance_at',
        'last_transfer_amount',
        'last_transfer_at',
        'last_transfer_status',
        'unconfirmed_count',
        'today_deposits',
        'today_sent',
        'today_sent_sum',
        'today_failed',
        'today_unconfirmed',
        'last_error',
        'last_error_at',
        'last_seen_at',
        'last_ip',
    ];

    protected function casts(): array
    {
        return [
            'app_version_code' => 'integer',
            'monitor_running' => 'boolean',
            'accessibility_enabled' => 'boolean',
            'ussd_busy' => 'boolean',
            'battery_pct' => 'integer',
            'charging' => 'boolean',
            'last_balance' => 'decimal:2',
            'last_balance_at' => 'datetime',
            'last_transfer_amount' => 'decimal:2',
            'last_transfer_at' => 'datetime',
            'unconfirmed_count' => 'integer',
            'today_deposits' => 'integer',
            'today_sent' => 'integer',
            'today_sent_sum' => 'decimal:2',
            'today_failed' => 'integer',
            'today_unconfirmed' => 'integer',
            'last_error_at' => 'datetime',
            'last_seen_at' => 'datetime',
        ];
    }

    public function appAccount(): BelongsTo
    {
        return $this->belongsTo(AppAccount::class, 'app_account_id');
    }

    public function isOffline(): bool
    {
        return $this->last_seen_at === null
            || $this->last_seen_at->lt(now()->subMinutes(self::OFFLINE_AFTER_MINUTES));
    }

    public function hasRecentError(): bool
    {
        return $this->last_error_at !== null
            && $this->last_error_at->gte(now()->subMinutes(self::RECENT_ERROR_MINUTES));
    }

    /** @return list<string> Human-readable problems, empty when healthy. */
    public function problems(): array
    {
        $out = [];
        if (! $this->accessibility_enabled) {
            $out[] = 'Accessibility off';
        }
        if ($this->unconfirmed_count > 0) {
            $out[] = $this->unconfirmed_count.' unconfirmed';
        }
        if ($this->hasRecentError()) {
            $out[] = 'Recent error';
        }
        if ($this->battery_pct !== null && $this->battery_pct <= 15 && ! $this->charging) {
            $out[] = 'Battery '.$this->battery_pct.'%';
        }

        return $out;
    }

    /** offline | stopped | problem | online */
    public function state(): string
    {
        if ($this->isOffline()) {
            // A phone whose last report said "stopped" was switched off on purpose.
            return $this->monitor_running ? 'offline' : 'stopped';
        }
        if (! $this->monitor_running) {
            return 'stopped';
        }

        return $this->problems() === [] ? 'online' : 'problem';
    }
}
