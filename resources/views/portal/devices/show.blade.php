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
        Exchange {{ $account?->exchange_number ?: '—' }} · app v{{ $device->app_version ?: '?' }} ·
        last report {{ $device->last_seen_at?->diffForHumans() ?? 'never' }}.
        Events made while the phone was offline arrive when it reconnects and are marked “sent late”.
    </p>
</div>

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
@endsection
