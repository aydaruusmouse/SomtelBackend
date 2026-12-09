@extends('portal.layout')

@section('title', 'Customer '.$customer->phone)

@section('content')
<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-start;justify-content:space-between;gap:1rem;">
    <div>
    <h1>Customer</h1>
    <p>Phone <strong style="color:var(--text);font-weight:700;">{{ $customer->phone }}</strong>
        @if($customer->username)
            · Username <strong style="color:var(--text);">{{ $customer->username }}</strong>
        @endif
        @if($customer->exchange_number)
            · Exchange <span class="cell-mono">{{ $customer->exchange_number }}</span>
        @endif
        · ID <span class="cell-mono">#{{ $customer->id }}</span>
        @if($customer->agent)
            · Marked by <a href="{{ route('portal.agents.show', $customer->agent) }}">{{ $customer->agent->name }}</a>
            <span class="badge badge--muted">{{ $customer->agent->code }}</span>
        @endif
    </p>
    </div>
    <button type="button" class="btn btn--secondary btn--tiny"
        data-open-modal="modal-edit-customer"
        data-edit-action="{{ route('portal.customers.update', $customer) }}"
        data-username="{{ $customer->username }}"
        data-exchange_number="{{ $customer->exchange_number }}"
        data-phone="{{ $customer->phone }}"
        data-agent_id="{{ $customer->agent_id }}">Edit customer</button>
</div>

@if(session('plain_license_key'))
    <div class="flash flash--warn" style="margin-bottom:1.5rem;">
        <strong style="display:block;margin-bottom:0.75rem;font-size:0.95rem;">Share with the customer once</strong>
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

<div class="card">
    <h2 style="margin:0 0 1rem;font-size:1.05rem;font-weight:700;">Licenses</h2>
    @forelse($customer->licenses as $license)
        <div class="license-block">
            <div class="license-title">
                #{{ $license->id }}
                @if($license->label)
                    — {{ $license->label }}
                @endif
                @if($license->isRevoked())
                    <span class="badge" style="background:var(--danger-bg);color:#b91c1c;margin-left:0.35rem;">Revoked</span>
                @elseif($license->isExpired())
                    <span class="badge" style="background:#fff7ed;color:#c2410c;margin-left:0.35rem;">Expired</span>
                @else
                    <span class="badge badge--ok" style="margin-left:0.35rem;">Active</span>
                @endif
            </div>
            <p class="hint" style="margin:0;">
                Max devices: {{ $license->max_activations }}
                · Activations used: {{ $license->activations_count }}
                · Expires: {{ $license->expires_at?->copy()->timezone(config('licensing.portal_timezone'))->format('Y-m-d H:i:s') ?? 'Never' }}
                · Remaining: {{ $license->remainingDaysLabel() }}
                @if($license->revoked_at)
                    · Revoked at {{ $license->revoked_at->format('Y-m-d H:i') }}
                @endif
            </p>
            @if($license->activations->isNotEmpty())
                <ul class="hint" style="margin:0.5rem 0 0;padding-left:1.1rem;">
                    @foreach($license->activations as $activation)
                        <li style="margin-bottom:0.25rem;">
                            Device <span class="cell-mono">{{ Str::limit($activation->device_id, 20) }}</span>
                            · first login {{ $activation->activated_at?->format('Y-m-d H:i') ?? '—' }}
                            · app {{ $activation->app_version ? 'v'.$activation->app_version.($activation->app_version_code ? ' ('.$activation->app_version_code.')' : '') : '—' }}
                            @if($activation->app_version_reported_at)
                                <span title="Last reported {{ $activation->app_version_reported_at->format('Y-m-d H:i') }}">· seen {{ $activation->app_version_reported_at->diffForHumans() }}</span>
                            @endif
                        </li>
                    @endforeach
                </ul>
            @endif
            @if($license->activations_count >= $license->max_activations)
                <p class="hint" style="margin:0.65rem 0 0;color:#b45309;">
                    Activation limit reached — customer cannot sign in on another phone until you reset devices or raise max devices.
                </p>
                <form action="{{ route('portal.licenses.reset-activations', $license) }}" method="post" style="margin-top:0.65rem;" onsubmit="return confirm('Clear all device slots for this license? Customer can sign in again after reinstall.');">
                    @csrf
                    <button type="submit" class="btn btn--secondary">Reset device activations</button>
                </form>
            @endif
            @if(!$license->isUsable())
                <form action="{{ route('portal.licenses.activate', $license) }}" method="post" style="margin-top:0.85rem;">
                    @csrf
                    <div class="field" style="max-width:16rem;margin-bottom:0.75rem;">
                        <label for="expires_at_{{ $license->id }}">New expiry <span style="font-weight:400;color:var(--text-secondary);">(optional)</span></label>
                        <input id="expires_at_{{ $license->id }}" type="datetime-local" step="1" name="expires_at" min="{{ now(config('licensing.portal_timezone'))->format('Y-m-d\TH:i:s') }}" value="{{ old('expires_at') }}">
                        <p class="hint">Leave empty to extend 30 days from today. Customer keeps the same license key.</p>
                    </div>
                    <button type="submit" class="btn btn--primary">Reactivate license</button>
                </form>
            @else
                <form action="{{ route('portal.licenses.extend', $license) }}" method="post" style="margin-top:0.85rem;">
                    @csrf
                    <div class="field" style="max-width:16rem;margin-bottom:0.75rem;">
                        <label for="extend_at_{{ $license->id }}">Change expiry</label>
                        <input id="extend_at_{{ $license->id }}" type="datetime-local" step="1" name="expires_at" required
                            min="{{ now(config('licensing.portal_timezone'))->format('Y-m-d\TH:i:s') }}" value="{{ old('expires_at', $license->expires_at?->copy()->timezone(config('licensing.portal_timezone'))->format('Y-m-d\TH:i:s')) }}">
                        <p class="hint">The customer stays signed in; the app shows the new date within minutes.</p>
                        @error('expires_at')<p class="error">{{ $message }}</p>@enderror
                    </div>
                    <button type="submit" class="btn btn--primary">Save expiry</button>
                </form>
                <form action="{{ route('portal.licenses.revoke', $license) }}" method="post" style="margin-top:0.85rem;" onsubmit="return confirm('Revoke this license? The phone stops and signs out within a few minutes once it is online.');">
                    @csrf
                    <button type="submit" class="btn btn--danger">Revoke license</button>
                </form>
            @endif
            <form action="{{ route('portal.licenses.add-days', $license) }}" method="post" style="margin-top:0.85rem;display:flex;gap:0.5rem;align-items:flex-end;flex-wrap:wrap;">
                @csrf
                <div class="field" style="max-width:10rem;margin:0;">
                    <label for="add_days_{{ $license->id }}">Give trial / free days</label>
                    <input id="add_days_{{ $license->id }}" type="number" name="days" min="1" max="3650" value="7" required>
                </div>
                <button type="submit" class="btn">Add days</button>
            </form>
        </div>
    @empty
        <p class="hint" style="margin:0;">No licenses linked to this account.</p>
    @endforelse
</div>

@if(isset($usageSummaries))
<div class="card" style="margin-top:1.5rem;">
    <h2 style="margin:0 0 1rem;font-size:1.05rem;font-weight:700;">Monthly usage (from app)</h2>
    <p class="hint" style="margin:0 0 1rem;">Synced when the customer signs in online (or logs out). Days = distinct days the app ran; transfers = successful send-money USSD runs.</p>
    @if($usageSummaries->isNotEmpty())
    <table style="width:100%;border-collapse:collapse;font-size:0.9rem;">
        <thead>
            <tr style="text-align:left;border-bottom:1px solid var(--border);">
                <th style="padding:0.5rem 0;">Month</th>
                <th style="padding:0.5rem 0;">Days active</th>
                <th style="padding:0.5rem 0;">Transfers</th>
                <th style="padding:0.5rem 0;">Total amount</th>
                <th style="padding:0.5rem 0;">Last sync</th>
            </tr>
        </thead>
        <tbody>
            @foreach($usageSummaries as $row)
                <tr style="border-bottom:1px solid var(--border);">
                    <td style="padding:0.55rem 0;">{{ $row->period }}</td>
                    <td style="padding:0.55rem 0;">{{ $row->days_active }}</td>
                    <td style="padding:0.55rem 0;">{{ $row->transfer_count }}</td>
                    <td style="padding:0.55rem 0;">{{ number_format($row->transfer_sum, 2) }}</td>
                    <td style="padding:0.55rem 0;" class="hint">{{ $row->last_synced_at?->format('Y-m-d H:i') ?? '—' }}</td>
                </tr>
            @endforeach
        </tbody>
    </table>
    @else
    <p class="hint" style="margin:0;">No usage synced yet. Customer must sign in with the <strong>new app build</strong> while online. After login, this table shows at least 1 active day for the current month.</p>
    @endif
</div>
@endif

<div class="btn-row">
    <a href="{{ route('portal.customers.index') }}" class="btn btn--secondary">← All customers</a>
    <a href="{{ route('portal.customers.index', ['new' => 1]) }}" class="btn btn--primary">+ Another customer</a>
</div>

@include('portal.partials.modal-edit-customer', [
    'updateRoute' => 'portal.customers.update',
    'includeAgent' => true,
    'agents' => $agents,
])
@endsection
