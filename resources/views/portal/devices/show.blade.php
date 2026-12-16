@extends('portal.layout')

@section('title', 'Device history')

@section('content')
@php
    $account = $device->appAccount;
    $money = fn ($v) => $v === null ? '' : '$'.number_format((float) $v, 2);
    $typeLabels = [
        'transfer' => 'Transfer',
        'transfer_confirmed' => 'Confirmed by SMS',
        'error' => 'Error',
        'monitor_start' => 'Monitor started',
        'monitor_stop' => 'Monitor stopped',
    ];
    $statusClass = ['sent' => 'badge--ok', 'unconfirmed' => 'badge--warn', 'failed' => 'badge--danger'];
@endphp

<div class="page-header">
    <a href="{{ route('portal.devices.index') }}" class="cell-sub">← Devices</a>
    <h1>{{ $account?->username ?: $account?->phone ?: 'Device' }}</h1>
    <p>
        Exchange {{ $account?->exchange_number ?: '—' }} ·
        @if($device->phoneLabel() !== '') <strong>{{ $device->phoneLabel() }}</strong> · @endif
        app v{{ $device->app_version ?: '?' }} ·
        last report {{ $device->last_seen_at?->diffForHumans() ?? 'never' }}.
        Events made while the phone was offline arrive when it reconnects and are marked “sent late”.
    </p>
</div>

<style>
    .dl-tabs { display:flex; gap:.25rem; border-bottom:1px solid var(--border); margin-bottom:1rem; }
    .dl-tab { padding:.6rem 1rem; color:#64748b; font-weight:600; font-size:.9rem; border-bottom:2px solid transparent; margin-bottom:-1px; }
    .dl-tab.is-active { color:#0f172a; border-bottom-color:var(--accent); }
    .dl-tab .n { display:inline-block; min-width:1.3rem; margin-left:.35rem; padding:0 .4rem; border-radius:999px; background:#fee2e2; color:#b91c1c; font-size:.72rem; text-align:center; }
    .log-level { display:inline-block; width:1.4rem; text-align:center; border-radius:6px; font-weight:700; font-size:.75rem; }
    .log-level--E, .log-level--F { background:#fee2e2; color:#b91c1c; }
    .log-level--W { background:#fef3c7; color:#92400e; }
    .log-level--I, .log-level--D, .log-level--V { background:#f1f5f9; color:#64748b; }
    .log-text { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size:.8rem; white-space:pre-wrap; word-break:break-word; }
</style>
<nav class="dl-tabs">
    <a href="{{ route('portal.devices.show', $device) }}" class="dl-tab {{ $view === 'events' ? 'is-active' : '' }}">Events</a>
    <a href="{{ route('portal.devices.show', [$device, 'view' => 'logs']) }}" class="dl-tab {{ $view === 'logs' ? 'is-active' : '' }}">Problems @if($logCount)<span class="n" title="Lines in the last 24 h">{{ $logCount }}</span>@endif</a>
</nav>

@if($view === 'logs')
@if($typeCounts->isNotEmpty())
<div class="device-filters" style="margin-bottom:.75rem;">
    <a href="{{ route('portal.devices.show', [$device, 'view' => 'logs']) }}" class="device-filter {{ request('type') ? '' : 'active' }}">All</a>
    @foreach($typeCounts as $t => $n)
        <a href="{{ route('portal.devices.show', [$device, 'view' => 'logs', 'type' => $t]) }}" class="device-filter {{ request('type') === $t ? 'active' : '' }}">{{ \App\Models\DeviceLog::TYPES[$t] ?? $t }} <span>{{ $n }}</span></a>
    @endforeach
</div>
@endif
@include('portal.partials.list-filter', ['placeholder' => 'Search problem text, e.g. 546, step 2…', 'dateLabel' => 'Date', 'keep' => ['view', 'type']])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead>
                <tr><th style="width:9.5rem;">When</th><th style="width:14rem;">Problem</th><th>Where · details</th></tr>
            </thead>
            <tbody>
                @forelse($logs as $log)
                    <tr>
                        <td>
                            {{ $log->logged_at->format('d M H:i:s') }}
                            @if($log->received_at->diffInMinutes($log->logged_at, true) > 10)
                                <div class="cell-sub text-warn">sent late · {{ $log->received_at->format('d M H:i') }}</div>
                            @endif
                        </td>
                        <td><span class="log-level log-level--{{ $log->level }}">{{ $log->level }}</span> <strong>{{ $log->typeLabel() }}</strong></td>
                        <td class="log-text">{{ $log->message }}</td>
                    </tr>
                @empty
                    <tr>
                        <td colspan="3" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            No problems reported. The app reports failures (Somtel busy, screen timeouts, wrong screen, failed transfers…) with each report, also after time offline. Needs app 1.13 or newer.
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

@if($logs->hasPages())
    <div class="pagination-bar">
        @if($logs->onFirstPage())
            <span>← Newer</span>
        @else
            <a href="{{ $logs->previousPageUrl() }}">← Newer</a>
        @endif
        @if($logs->hasMorePages())
            <a href="{{ $logs->nextPageUrl() }}">Older →</a>
        @else
            <span>Older →</span>
        @endif
    </div>
@endif
@else
@include('portal.partials.list-filter', ['placeholder' => 'Search type, status, amount or message…', 'dateLabel' => 'Date'])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead>
                <tr>
                    <th>When</th>
                    <th>Event</th>
                    <th>Amount</th>
                    <th>Details</th>
                </tr>
            </thead>
            <tbody>
                @forelse($events as $event)
                    <tr>
                        <td>
                            {{ $event->occurred_at->format('d M H:i:s') }}
                            @if($event->wasDelayed())
                                <div class="cell-sub text-warn">sent late · {{ $event->received_at->format('d M H:i') }}</div>
                            @endif
                        </td>
                        <td>
                            <span class="{{ $event->type === 'error' ? 'text-danger' : '' }}">{{ $typeLabels[$event->type] ?? $event->type }}</span>
                            @if($event->status)
                                <span class="badge {{ $statusClass[$event->status] ?? 'badge--muted' }}">{{ $event->status }}</span>
                            @endif
                        </td>
                        <td>{{ $money($event->amount) }}</td>
                        <td class="cell-error">{{ $event->message }}</td>
                    </tr>
                @empty
                    <tr>
                        <td colspan="4" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            No events yet. They appear after the phone reports a transfer, an error, or a monitor start/stop.
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

@if($events->hasPages())
    <div class="pagination-bar">
        @if($events->onFirstPage())
            <span>← Newer</span>
        @else
            <a href="{{ $events->previousPageUrl() }}">← Newer</a>
        @endif
        @if($events->hasMorePages())
            <a href="{{ $events->nextPageUrl() }}">Older →</a>
        @else
            <span>Older →</span>
        @endif
    </div>
@endif
@endif
@endsection
