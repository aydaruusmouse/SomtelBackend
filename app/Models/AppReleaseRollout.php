<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

class AppReleaseRollout extends Model
{
    public const TESTERS = 'testers';
    public const EVERYONE = 'everyone';
    public const PAUSED = 'paused';
    public const MODES = [self::TESTERS, self::EVERYONE, self::PAUSED];

    protected $fillable = ['version_code', 'version_name', 'mode', 'note', 'updated_by'];

    protected function casts(): array
    {
        return ['version_code' => 'integer'];
    }

    public function updatedBy(): BelongsTo
    {
        return $this->belongsTo(User::class, 'updated_by');
    }
}
