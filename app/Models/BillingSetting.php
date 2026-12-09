<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;

/** Single row: SLSH rate, grace days after expiry and the renewal reminder schedule. */
class BillingSetting extends Model
{
    protected $fillable = ['slsh_rate', 'grace_days', 'reminder_days_before', 'reminder_time', 'support_phone'];

    protected function casts(): array
    {
        return ['slsh_rate' => 'decimal:2', 'grace_days' => 'integer', 'reminder_days_before' => 'integer'];
    }

    public static function current(): self
    {
        return self::query()->first() ?? self::query()->create([]);
    }

    public function slsh(float|string $usd): int
    {
        // Rounded to 100 SLSH, the way prices are quoted.
        return (int) (round(((float) $usd * (float) $this->slsh_rate) / 100) * 100);
    }

    public function toApi(): array
    {
        return [
            'slsh_rate' => (float) $this->slsh_rate,
            'grace_days' => $this->grace_days,
            'reminder_days_before' => $this->reminder_days_before,
            'reminder_time' => $this->reminder_time,
            'support_phone' => $this->support_phone,
        ];
    }
}
