<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;

class PricingSetting extends Model
{
    protected $fillable = [
        'premium_agent_commission_fixed',
        'normal_agent_commission_percent',
    ];

    protected function casts(): array
    {
        return [
            'premium_agent_commission_fixed' => 'decimal:2',
            'normal_agent_commission_percent' => 'decimal:2',
        ];
    }

    public static function current(): self
    {
        $row = static::query()->first();
        if ($row) {
            return $row;
        }

        return static::query()->create([
            'premium_agent_commission_fixed' => 5,
            'normal_agent_commission_percent' => 2.5,
        ]);
    }
}
