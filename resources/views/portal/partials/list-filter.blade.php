{{-- Search + date range bar for portal tables. Props: $placeholder, $dateLabel, $keep (query keys to preserve). --}}
@php
    $keep = $keep ?? [];
    $hasFilter = request()->filled('q') || request()->filled('from') || request()->filled('to');
@endphp
<form method="get" class="list-filter" data-turbo-action="replace">
    @foreach ($keep as $k)
        @if (request()->filled($k))
            <input type="hidden" name="{{ $k }}" value="{{ request()->query($k) }}">
        @endif
    @endforeach
    <div class="list-filter__search">
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true"><circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/></svg>
        <input type="search" name="q" value="{{ request()->query('q') }}" placeholder="{{ $placeholder ?? 'Search…' }}" aria-label="Search">
    </div>
    <label class="list-filter__date">
        <span>{{ $dateLabel ?? 'From' }}</span>
        <input type="date" name="from" value="{{ request()->query('from') }}">
    </label>
    <label class="list-filter__date">
        <span>To</span>
        <input type="date" name="to" value="{{ request()->query('to') }}">
    </label>
    <button type="submit" class="btn btn--primary btn--tiny">Filter</button>
    @if ($hasFilter)
        <a class="btn btn--secondary btn--tiny" href="{{ request()->url() }}{{ collect($keep)->filter(fn ($k) => request()->filled($k))->isNotEmpty() ? '?'.http_build_query(request()->only($keep)) : '' }}">Clear</a>
    @endif
</form>
