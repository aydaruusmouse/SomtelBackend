<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Builder;
use Illuminate\Database\Eloquent\Model;

class LicensePlan extends Model
{
    protected $fillable = ['name', 'days', 'price', 'currency', 'is_active', 'sort'];

    protected function casts(): array
    {
        return ['days' => 'integer', 'price' => 'decimal:2', 'is_active' => 'boolean', 'sort' => 'integer'];
    }

    public function scopeActive(Builder $q): Builder
    {
        return $q->where('is_active', true)->orderBy('sort')->orderBy('days');
    }

    public function toApi(): array
    {
        return [
            'id' => $this->id,
            'name' => $this->name,
            'days' => $this->days,
            'price' => (string) $this->price,
            'currency' => $this->currency,
            'price_slsh' => BillingSetting::current()->slsh($this->price),
        ];
    }
}
