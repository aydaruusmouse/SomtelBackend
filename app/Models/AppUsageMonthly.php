<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

class AppUsageMonthly extends Model
{
    protected $table = 'app_usage_monthly';

    protected $fillable = [
        'app_account_id',
        'device_id',
        'period',
        'days_active',
        'transfer_count',
        'transfer_sum',
        'last_synced_at',
    ];

    protected function casts(): array
    {
        return [
            'days_active' => 'integer',
            'transfer_count' => 'integer',
            'transfer_sum' => 'decimal:2',
            'last_synced_at' => 'datetime',
        ];
    }

    public function appAccount(): BelongsTo
    {
        return $this->belongsTo(AppAccount::class, 'app_account_id');
    }
}
