<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Relations\HasMany;
use Illuminate\Foundation\Auth\User as Authenticatable;
use Illuminate\Support\Str;

class Agent extends Authenticatable
{
    protected $fillable = [
        'name',
        'phone',
        'email',
        'password',
        'code',
        'exchange_commission',
        'is_active',
    ];

    protected $hidden = [
        'password',
        'remember_token',
    ];

    protected function casts(): array
    {
        return [
            'password' => 'hashed',
            'is_active' => 'boolean',
            'exchange_commission' => 'decimal:2',
        ];
    }

    public function customers(): HasMany
    {
        return $this->hasMany(AppAccount::class, 'agent_id');
    }

    public static function findActiveByCode(?string $raw): ?self
    {
        $code = strtoupper(trim((string) $raw));
        if ($code === '') {
            return null;
        }

        return static::query()
            ->whereRaw('UPPER(code) = ?', [$code])
            ->where('is_active', true)
            ->first();
    }

    public static function generateCode(): string
    {
        do {
            $code = 'AG-'.strtoupper(Str::random(5));
        } while (static::query()->where('code', $code)->exists());

        return $code;
    }
}
