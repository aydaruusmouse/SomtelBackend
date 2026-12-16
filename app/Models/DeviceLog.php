<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;

class DeviceLog extends Model
{
    public $timestamps = false;

    /** Days a log line is kept. */
    public const KEEP_DAYS = 14;

    protected $fillable = ['app_account_id', 'device_id', 'level', 'tag', 'message', 'logged_at', 'received_at'];

    protected function casts(): array
    {
        return ['logged_at' => 'datetime', 'received_at' => 'datetime'];
    }
}
