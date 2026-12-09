<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

class DeviceEvent extends Model
{
    public $timestamps = false;

    protected $fillable = [
        'app_account_id',
        'device_id',
        'client_event_id',
        'type',
        'amount',
        'status',
        'message',
        'occurred_at',
        'received_at',
    ];

    protected function casts(): array
    {
        return [
            'amount' => 'decimal:2',
            'occurred_at' => 'datetime',
            'received_at' => 'datetime',
        ];
    }

    public function appAccount(): BelongsTo
    {
        return $this->belongsTo(AppAccount::class, 'app_account_id');
    }

    /** Arrived well after it happened — the phone was offline. */
    public function wasDelayed(): bool
    {
        return $this->received_at->diffInMinutes($this->occurred_at, true) >= 10;
    }
}
