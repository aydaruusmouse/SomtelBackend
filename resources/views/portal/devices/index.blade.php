@extends('portal.layout')

@section('title', 'Devices')

@section('content')
@php
    $stateBadge = [
        'online' => ['badge--ok', 'Online'],
        'problem' => ['badge--warn', 'Needs attention'],
        'offline' => ['badge--danger', 'Offline'],
        'stopped' => ['badge--muted', 'Monitor stopped'],
    ];
    $filterLabels = [
        'all' => 'All',
        'online' => 'Online',
        'problem' => 'Needs attention',
        'offline' => 'Offline',
        'stopped' => 'Stopped',
        'outdated' => 'Old version',
    ];
    $money = fn ($v) => $v === null ? '—' : '$'.number_format((float) $v, 2);
@endphp

<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-end;justify-content:space-between;gap:1rem;">
    <div>
        <h1>Devices</h1>
        <p>Live status reported by each phone every 3 minutes. No report for {{ \App\Models\DeviceStatus::OFFLINE_AFTER_MINUTES }} minutes = offline.</p>
    </div>
    <a href="{{ route('portal.devices.index', ['filter' => $filter]) }}" class="btn btn--secondary">Refresh</a>
</div>

<div class="stat-grid">
    <div class="stat-card stat-card--ok">
        <div class="stat-value">{{ $counts['online'] }}</div>
        <div class="stat-label">Online</div>
        <div class="stat-delta">{{ $counts['all'] }} phones reporting</div>
    </div>
    <div class="stat-card stat-card--warn">
        <div class="stat-value">{{ $counts['problem'] }}</div>
        <div class="stat-label">Needs attention</div>
        <div class="stat-delta">Accessibility off, unconfirmed, errors</div>
    </div>
    <div class="stat-card stat-card--danger">
        <div class="stat-value">{{ $counts['offline'] }}</div>
        <div class="stat-label">Offline</div>
        <div class="stat-delta">Monitor was on, then went silent</div>
    </div>
    <div class="stat-card">
        <div class="stat-value">{{ $counts['outdated'] }}</div>
        <div class="stat-label">Old app version</div>
        <div class="stat-delta">Latest reported: build {{ $latestVersionCode ?: '—' }}</div>
    </div>
</div>

<div class="device-filters">
    @foreach($filterLabels as $key => $label)
        <a href="{{ route('portal.devices.index', array_merge(request()->only(['q', 'from', 'to']), ['filter' => $key])) }}"
           class="device-filter {{ $filter === $key ? 'active' : '' }}">{{ $label }} <span>{{ $counts[$key] }}</span></a>
    @endforeach
</div>

@include('portal.partials.list-filter', ['placeholder' => 'Search customer, exchange #, phone or version…', 'dateLabel' => 'Last seen', 'keep' => ['filter']])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead>
                <tr>
                    <th>Customer</th>
                    <th>Status</th>
                    <th>Balance</th>
                    <th>Last transfer</th>
                    <th>Today</th>
                    <th>Last error</th>
                    <th>Phone</th>
                    <th>Last seen</th>
                </tr>
            </thead>
            <tbody>
                @forelse($devices as $device)
                    @php
                        $account = $device->appAccount;
                        $state = $device->state();
                        [$badgeClass, $badgeLabel] = $stateBadge[$state];
                    @endphp
                    <tr>
                        <td>
                            @if($account)
                                <a href="{{ route('portal.customers.show', $account) }}">{{ $account->username ?: $account->phone }}</a>
                                <div class="cell-sub cell-mono">{{ $account->exchange_number ?: $account->phone }}</div>
                            @else
                                —
                            @endif
                        </td>
                        <td>
                            <span class="badge {{ $badgeClass }}">{{ $badgeLabel }}</span>
                            <div class="cell-sub">
                                @if($state === 'problem')
                                    {{ implode(' · ', $device->problems()) }}
                                @elseif($device->monitor_running)
                                    {{ $device->mode === 'sms' ? 'SMS mode' : 'Balance loop' }}{{ $device->ussd_busy ? ' · working' : '' }}
                                @endif
                            </div>
                        </td>
                        <td>
                            {{ $money($device->last_balance) }}
                            @if($device->last_balance_at)
                                <div class="cell-sub">{{ $device->last_balance_at->diffForHumans() }}</div>
                            @endif
                        </td>
                        <td>
                            @if($device->last_transfer_at)
                                {{ $money($device->last_transfer_amount) }}
                                @php
                                    $tClass = ['sent' => 'badge--ok', 'unconfirmed' => 'badge--warn', 'failed' => 'badge--danger'][$device->last_transfer_status] ?? 'badge--muted';
                                @endphp
                                <span class="badge {{ $tClass }}">{{ $device->last_transfer_status }}</span>
                                <div class="cell-sub">{{ $device->last_transfer_at->diffForHumans() }}</div>
                            @else
                                —
                            @endif
                        </td>
                        <td>
                            @if($device->last_seen_at?->isToday())
                                {{ $device->today_sent }} sent · {{ $money($device->today_sent_sum) }}
                                <div class="cell-sub">
                                    {{ $device->today_deposits }} deposits
                                    @if($device->today_failed) · <span class="text-danger">{{ $device->today_failed }} failed</span>@endif
                                    @if($device->today_unconfirmed) · <span class="text-warn">{{ $device->today_unconfirmed }} unconfirmed</span>@endif
                                </div>
                            @else
                                —
                                <div class="cell-sub">No report today</div>
                            @endif
                        </td>
                        <td class="cell-error">
                            @if($device->last_error)
                                <span class="{{ $device->hasRecentError() ? 'text-danger' : '' }}">{{ $device->last_error }}</span>
                                <div class="cell-sub">{{ $device->last_error_at?->diffForHumans() }}</div>
                            @else
                                —
                            @endif
                        </td>
                        <td>
                            @if($device->phoneLabel() !== '')
                                <div style="font-weight:600;">{{ $device->phoneLabel() }}</div>
                            @endif
                            v{{ $device->app_version ?: '?' }}
                            @if($device->app_version_code !== null && $device->app_version_code < $latestVersionCode)
                                <span class="badge badge--warn">old</span>
                            @endif
                            <div class="cell-sub">
                                @if($device->battery_pct !== null)
                                    Battery {{ $device->battery_pct }}%{{ $device->charging ? ' ⚡' : '' }}
                                @endif
                                @unless($device->accessibility_enabled) · <span class="text-danger">Accessibility off</span>@endunless
                            </div>
                        </td>
                        <td>
                            {{ $device->last_seen_at?->diffForHumans() ?? 'never' }}
                            <div class="cell-sub">{{ $device->last_seen_at?->format('d M H:i') }}</div>
                            <a href="{{ route('portal.devices.show', $device) }}" class="link-arrow cell-sub">History</a>
                        </td>
                    </tr>
                @empty
                    <tr>
                        <td colspan="8" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            @if($filter === 'all')
                                No phone has reported yet. Phones start reporting after updating to app 1.3.9 or newer.
                            @else
                                No phones in this group.
                            @endif
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>
@endsection
