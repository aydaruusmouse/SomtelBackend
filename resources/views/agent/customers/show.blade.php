@extends('portal.layout')

@section('title', ($customer->username ?: $customer->phone).' · Customer')

@section('content')
@php
    $primaryLicense = $customer->primaryLicense();
@endphp

<div class="page-toolbar">
    <a href="{{ route('agent.customers.index') }}" class="page-back-link">← My customers</a>
</div>

@if(session('plain_license_key'))
    <div class="flash flash--warn" style="margin-bottom:1.25rem;">
        <strong style="display:block;margin-bottom:0.75rem;font-size:0.95rem;">Share with the customer once</strong>
        <p class="hint" style="margin:0 0 0.75rem;">Copy these credentials now — they will not be shown again after you leave this page.</p>
        <div class="secret-box" style="margin-top:0;background:#fffbeb;border-style:solid;">
            <div style="margin-bottom:0.5rem;"><strong>License key</strong></div>
            {{ session('plain_license_key') }}
            @if(session('plain_password'))
                <div style="margin:1rem 0 0.5rem;"><strong>App password</strong></div>
                {{ session('plain_password') }}
            @endif
        </div>
    </div>
@endif

<div class="card customer-profile-card">
    <div class="customer-profile-top">
        <div style="min-width:0;flex:1;">
            <div class="hint" style="margin:0 0 0.35rem;font-size:0.72rem;text-transform:uppercase;letter-spacing:0.07em;font-weight:700;">Customer account</div>
            <h1 class="customer-profile-name">{{ $customer->username ?: $customer->phone }}</h1>
            <p class="customer-profile-sub">
                @if($customer->username)
                    <span class="cell-mono">{{ $customer->phone }}</span>
                @endif
                @if($customer->exchange_number)
                    @if($customer->username) · @endif
                    Exchange <span class="cell-mono">{{ $customer->exchange_number }}</span>
                @endif
            </p>
            <div style="margin-top:0.65rem;">
                @include('portal.partials.license-status', ['account' => $customer])
            </div>
        </div>
        <span class="badge badge--muted customer-profile-badge">Marked to you</span>
    </div>

    <div class="detail-meta-grid">
        <div class="detail-meta-item">
            <span class="detail-meta-label">Phone</span>
            <span class="detail-meta-value cell-mono">{{ $customer->phone }}</span>
        </div>
        <div class="detail-meta-item">
            <span class="detail-meta-label">Username</span>
            <span class="detail-meta-value">{{ $customer->username ?: '—' }}</span>
        </div>
        <div class="detail-meta-item">
            <span class="detail-meta-label">Exchange #</span>
            <span class="detail-meta-value cell-mono">{{ $customer->exchange_number ?: '—' }}</span>
        </div>
        <div class="detail-meta-item">
            <span class="detail-meta-label">Customer ID</span>
            <span class="detail-meta-value cell-mono">#{{ $customer->id }}</span>
        </div>
        <div class="detail-meta-item">
            <span class="detail-meta-label">Registered</span>
            <span class="detail-meta-value">{{ $customer->created_at?->format('M j, Y') ?? '—' }}</span>
        </div>
        <div class="detail-meta-item">
            <span class="detail-meta-label">License remaining</span>
            <span class="detail-meta-value">{{ $primaryLicense?->remainingDaysLabel() ?? '—' }}</span>
        </div>
    </div>
</div>

<div class="card card--flush">
    <div class="section-card-head">
        <h2>Licenses</h2>
        <p class="hint">Read-only view — contact admin to renew, reactivate, or change device limits.</p>
    </div>
    <div class="section-card-body">
        @forelse($customer->licenses as $license)
            @php
                $isRevoked = $license->isRevoked();
                $isExpired = $license->isExpired();
                $expiresSoon = !$isRevoked && !$isExpired && $license->expires_at !== null && $license->expires_at->lte(now()->addDays(14));
            @endphp
            <div class="license-card">
                <div class="license-card-header">
                    <div class="license-card-title">
                        License <span class="cell-mono">#{{ $license->id }}</span>
                        @if($license->label)
                            <span>· {{ $license->label }}</span>
                        @endif
                    </div>
                    @if($isRevoked)
                        <span class="badge" style="background:var(--danger-bg);color:#b91c1c;">Revoked</span>
                    @elseif($isExpired)
                        <span class="badge" style="background:#fff7ed;color:#c2410c;">Expired</span>
                    @else
                        <span class="badge badge--ok">Active</span>
                    @endif
                </div>

                <div class="license-metrics">
                    <div>
                        <span class="license-metric-label">Max devices</span>
                        <span class="license-metric-value">{{ $license->max_activations }}</span>
                    </div>
                    <div>
                        <span class="license-metric-label">Activations used</span>
                        <span class="license-metric-value">{{ $license->activations_count }}</span>
                    </div>
                    <div>
                        <span class="license-metric-label">Expires</span>
                        <span class="license-metric-value">{{ $license->expires_at?->format('M j, Y') ?? 'Never' }}</span>
                    </div>
                    <div>
                        <span class="license-metric-label">Remaining</span>
                        <span class="license-metric-value">{{ $license->remainingDaysLabel() }}</span>
                    </div>
                </div>

                @if($isExpired)
                    <p class="license-note license-note--danger">This license has expired. Ask admin to renew so the customer can sign in again.</p>
                @elseif($expiresSoon)
                    <p class="license-note license-note--warn">Expires {{ $license->expires_at->format('M j, Y') }} — contact admin before renewal is needed.</p>
                @elseif($license->activations_count === 0)
                    <p class="license-note license-note--warn" style="background:#f0f9ff;border-color:#bae6fd;color:#0369a1;">Customer has not signed in on any device yet.</p>
                @endif

                @if($license->activations->isNotEmpty())
                    <div class="license-devices">
                        <p class="license-devices-title">Registered devices</p>
                        <ul class="license-devices-list">
                            @foreach($license->activations as $activation)
                                <li>
                                    Device <span class="cell-mono">{{ Str::limit($activation->device_id, 24) }}</span>
                                    · first login {{ $activation->activated_at?->format('M j, Y · H:i') ?? '—' }}
                                </li>
                            @endforeach
                        </ul>
                    </div>
                @endif
            </div>
        @empty
            <p class="hint" style="margin:0;padding:1rem 0;text-align:center;">No licenses on this account.</p>
        @endforelse
    </div>
</div>
@endsection
