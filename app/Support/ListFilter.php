<?php

namespace App\Support;

use Carbon\Carbon;
use Illuminate\Database\Eloquent\Builder;
use Illuminate\Http\Request;
use Illuminate\Support\Collection;

/**
 * Search + date-range filter shared by every portal table (?q=, ?from=, ?to=).
 */
class ListFilter
{
    public string $q;
    public ?Carbon $from;
    public ?Carbon $to;

    public function __construct(Request $request)
    {
        $this->q = trim((string) $request->query('q', ''));
        $this->from = self::date($request->query('from'))?->startOfDay();
        $this->to = self::date($request->query('to'))?->endOfDay();
    }

    public static function from(Request $request): self
    {
        return new self($request);
    }

    private static function date($v): ?Carbon
    {
        if (! is_string($v) || ! preg_match('/^\d{4}-\d{2}-\d{2}$/', $v)) {
            return null;
        }
        try {
            return Carbon::createFromFormat('Y-m-d', $v);
        } catch (\Throwable) {
            return null;
        }
    }

    public function active(): bool
    {
        return $this->q !== '' || $this->from || $this->to;
    }

    /**
     * @param  array<int,string>  $columns  plain columns or "relation.column"
     */
    public function apply(Builder $query, array $columns, ?string $dateColumn = 'created_at'): Builder
    {
        if ($this->q !== '') {
            $like = '%'.str_replace(['%', '_'], ['\%', '\_'], $this->q).'%';
            $query->where(function (Builder $w) use ($columns, $like) {
                foreach ($columns as $col) {
                    if (str_contains($col, '.')) {
                        [$rel, $c] = explode('.', $col, 2);
                        $w->orWhereHas($rel, fn (Builder $r) => $r->where($c, 'like', $like));
                    } else {
                        $w->orWhere($col, 'like', $like);
                    }
                }
            });
        }
        if ($dateColumn) {
            if ($this->from) {
                $query->where($dateColumn, '>=', $this->from);
            }
            if ($this->to) {
                $query->where($dateColumn, '<=', $this->to);
            }
        }

        return $query;
    }

    /** Same filter for an already-loaded collection. */
    public function filterCollection(Collection $items, callable $text, ?callable $date = null): Collection
    {
        $needle = mb_strtolower($this->q);

        return $items->filter(function ($item) use ($needle, $text, $date) {
            if ($needle !== '' && ! str_contains(mb_strtolower((string) $text($item)), $needle)) {
                return false;
            }
            if ($date && ($this->from || $this->to)) {
                $d = $date($item);
                if (! $d) {
                    return false;
                }
                $d = Carbon::parse($d);
                if ($this->from && $d->lt($this->from)) {
                    return false;
                }
                if ($this->to && $d->gt($this->to)) {
                    return false;
                }
            }

            return true;
        })->values();
    }
}
