<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Builder;
use Illuminate\Database\Eloquent\Model;

class PaymentChannel extends Model
{
    protected $fillable = ['name', 'company', 'account_number', 'account_name', 'pay_code', 'pay_currency', 'instructions', 'is_active', 'sort'];

    protected function casts(): array
    {
        return ['is_active' => 'boolean', 'sort' => 'integer'];
    }

    public function scopeActive(Builder $q): Builder
    {
        return $q->where('is_active', true)->orderBy('sort')->orderBy('id');
    }

    public function toApi(): array
    {
        return [
            'id' => $this->id,
            'name' => $this->name,
            'company' => $this->company,
            'account_number' => $this->account_number,
            'account_name' => $this->account_name,
            'pay_code' => $this->pay_code,
            'pay_currency' => $this->pay_currency ?: 'USD',
            'instructions' => $this->instructions,
        ];
    }
}
