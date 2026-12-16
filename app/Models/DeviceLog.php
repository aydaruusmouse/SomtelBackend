<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;

class DeviceLog extends Model
{
    public $timestamps = false;

    /** Days a log line is kept. */
    public const KEEP_DAYS = 14;

    /** Problem types the app reports (tag column) → portal label. */
    public const TYPES = [
        'carrier_busy' => 'Somtel busy (546)',
        'connection' => 'Connection / MMI error',
        'invalid_value' => 'Invalid value (wrong screen typed)',
        'no_screen' => 'Screen did not open (timeout)',
        'step_timeout' => 'Step timed out',
        'wrong_screen' => 'Wrong USSD screen',
        'insufficient' => 'Not enough balance',
        'below_minimum' => 'Balance below minimum',
        'balance_failed' => 'Balance not read',
        'transfer_failed' => 'Transfer failed',
        'unconfirmed' => 'Transfer unconfirmed',
        'crash' => 'App crash',
        'error' => 'Other error',
    ];

    public function typeLabel(): string
    {
        return self::TYPES[$this->tag] ?? (string) $this->tag;
    }

    protected $fillable = ['app_account_id', 'device_id', 'level', 'tag', 'message', 'logged_at', 'received_at'];

    protected function casts(): array
    {
        return ['logged_at' => 'datetime', 'received_at' => 'datetime'];
    }
}
