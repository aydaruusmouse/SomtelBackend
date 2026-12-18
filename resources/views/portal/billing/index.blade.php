@extends('portal.layout')

@section('title', 'Billing')

@section('content')
@php
    $tz = config('licensing.portal_timezone', 'UTC');
    $monthUsd = $approvedMonth->where('currency', 'USD')->sum('amount');
@endphp
<style>
    .bl-stats { display:grid; grid-template-columns:repeat(auto-fit,minmax(12rem,1fr)); gap:1rem; margin-bottom:1.25rem; }
    .bl-stat { background:var(--surface); border:1px solid var(--border); border-radius:var(--radius); box-shadow:var(--shadow); padding:1.1rem 1.25rem; }
    .bl-stat__label { font-size:.72rem; font-weight:700; letter-spacing:.06em; text-transform:uppercase; color:var(--text-secondary); }
    .bl-stat__value { font-size:1.6rem; font-weight:800; letter-spacing:-.02em; margin-top:.35rem; }
    .bl-stat__sub { font-size:.8rem; color:var(--text-secondary); margin-top:.15rem; }
    .bl-stat--warn .bl-stat__value { color:#b45309; }
    .bl-stat--ok .bl-stat__value { color:#047857; }

    .bl-head { display:flex; align-items:center; justify-content:space-between; gap:1rem; margin-bottom:1rem; }
    .bl-head h2 { margin:0; font-size:1.05rem; font-weight:700; }
    .bl-head p { margin:.2rem 0 0; font-size:.82rem; color:var(--text-secondary); }

    .bl-tabs { display:flex; gap:.35rem; padding:.3rem; background:var(--surface-2); border-radius:12px; width:max-content; margin-bottom:1rem; }
    .bl-tab { padding:.45rem .9rem; border-radius:9px; color:var(--text-secondary); font-weight:600; font-size:.85rem; text-decoration:none; }
    .bl-tab.is-active { background:#fff; color:var(--text); box-shadow:0 1px 3px rgba(15,23,42,.12); }
    .bl-tab .n { display:inline-block; min-width:1.3rem; padding:0 .35rem; margin-left:.3rem; border-radius:999px; background:#f59e0b; color:#fff; font-size:.72rem; text-align:center; }

    .pill { display:inline-block; font-size:.72rem; font-weight:700; padding:.15rem .55rem; border-radius:999px; background:#f1f5f9; color:#475569; }
    .pill--pending { background:#fffbeb; color:#b45309; }
    .pill--approved { background:#ecfdf5; color:#047857; }
    .pill--rejected { background:#fef2f2; color:#b91c1c; }
    .pill--off { background:#f1f5f9; color:#94a3b8; }

    .bl-grid { display:grid; grid-template-columns:repeat(auto-fit,minmax(20rem,1fr)); gap:1.25rem; }
    .bl-grid .card { margin-bottom:0; }

    .bl-plan { display:flex; align-items:center; gap:1rem; padding:.85rem 1rem; border:1px solid var(--border); border-radius:14px; margin-bottom:.6rem; }
    .bl-plan__days { width:3.2rem; height:3.2rem; border-radius:12px; background:var(--accent-dim); color:var(--accent-text); display:flex; flex-direction:column; align-items:center; justify-content:center; font-weight:800; line-height:1; flex-shrink:0; }
    .bl-plan__days small { font-size:.62rem; font-weight:700; margin-top:.2rem; text-transform:uppercase; }
    .bl-plan__body { flex:1; min-width:0; }
    .bl-plan__name { font-weight:700; }
    .bl-plan__price { font-size:.85rem; color:var(--text-secondary); margin-top:.1rem; }
    .bl-plan__price b { color:var(--text); font-size:1rem; }

    .bl-chan { border:1px solid var(--border); border-radius:14px; padding:1rem; margin-bottom:.6rem; }
    .bl-chan__top { display:flex; align-items:center; justify-content:space-between; gap:.5rem; }
    .bl-chan__name { font-weight:800; font-size:1.05rem; }
    .bl-chan__co { font-size:.78rem; color:var(--text-secondary); }
    .bl-chan__no { font-family:ui-monospace,monospace; font-size:1.15rem; font-weight:700; color:var(--accent-text); margin-top:.4rem; }
    .bl-chan__code { font-family:ui-monospace,monospace; font-size:.78rem; background:var(--surface-2); padding:.2rem .45rem; border-radius:6px; display:inline-block; margin-top:.35rem; }

    .bl-kv { display:grid; grid-template-columns:1fr auto; gap:.55rem 1rem; font-size:.9rem; }
    .bl-kv dt { color:var(--text-secondary); }
    .bl-kv dd { margin:0; font-weight:700; text-align:right; }

    .bl-exp { display:flex; justify-content:space-between; align-items:center; padding:.6rem 0; border-top:1px solid var(--border); font-size:.88rem; }
    .bl-exp:first-child { border-top:0; }

    .bl-empty { text-align:center; padding:1.5rem 1rem; color:var(--text-secondary); font-size:.88rem; border:1px dashed var(--border); border-radius:14px; }
    .bl-actions { display:flex; gap:.4rem; }
    .field input[type="time"] { width:100%; padding:.7rem .9rem; border:1px solid var(--border); border-radius:10px; font-family:var(--font); font-size:.95rem; background:#fff; }
    .field input[type="time"]:focus { outline:none; border-color:#1AC9E6; box-shadow:0 0 0 3px rgba(34,211,238,.2); }
    .modal-foot { display:flex; justify-content:flex-end; gap:.6rem; margin-top:1.4rem; padding-top:1rem; border-top:1px solid var(--border); }
    .field--full { grid-column:1 / -1; }
</style>

<div class="page-header">
    <h1>Billing</h1>
    <p>Customers renew from the app: they pick a plan, pay a merchant below and tap “I paid”. Check the money arrived, then approve — the license is extended and the phone picks it up within a minute.</p>
</div>

@if (session('status'))<div class="flash flash--success">{{ session('status') }}</div>@endif
@if ($errors->any())<div class="flash flash--warn">{{ $errors->first() }}</div>@endif

<div class="bl-stats">
    <div class="bl-stat {{ $pendingCount ? 'bl-stat--warn' : '' }}">
        <div class="bl-stat__label">Waiting for approval</div>
        <div class="bl-stat__value">{{ $pendingCount }}</div>
        <div class="bl-stat__sub">{{ $pendingCount ? 'Check and approve below' : 'All caught up' }}</div>
    </div>
    <div class="bl-stat bl-stat--ok">
        <div class="bl-stat__label">Approved this month</div>
        <div class="bl-stat__value">${{ number_format($monthUsd, 2) }}</div>
        <div class="bl-stat__sub">{{ $approvedMonth->count() }} payment(s) · ≈ {{ number_format($settings->slsh($monthUsd)) }} SLSH</div>
    </div>
    <div class="bl-stat {{ $expiring->count() ? 'bl-stat--warn' : '' }}">
        <div class="bl-stat__label">Expiring / in grace</div>
        <div class="bl-stat__value">{{ $expiring->count() }}</div>
        <div class="bl-stat__sub">Being reminded in the app every day</div>
    </div>
    <div class="bl-stat">
        <div class="bl-stat__label">Exchange rate</div>
        <div class="bl-stat__value">{{ number_format((float) $settings->slsh_rate) }}</div>
        <div class="bl-stat__sub">SLSH per $1</div>
    </div>
</div>

{{-- Payments --}}
<div class="card">
    <div class="bl-head">
        <div><h2>Payments</h2><p>What customers reported paying from the app, and payments you recorded by hand.</p></div>
        <button type="button" class="btn btn--primary btn--tiny" data-open-modal="modal-record-payment">+ Record payment</button>
    </div>
    <nav class="bl-tabs">
        @foreach (['pending' => 'Pending', 'approved' => 'Approved', 'rejected' => 'Rejected', 'all' => 'All'] as $key => $label)
            <a href="{{ route('portal.billing.index', array_merge(request()->only(['q', 'from', 'to']), ['status' => $key])) }}" class="bl-tab {{ $status === $key ? 'is-active' : '' }}">{{ $label }}@if ($key === 'pending' && $pendingCount)<span class="n">{{ $pendingCount }}</span>@endif</a>
        @endforeach
    </nav>
    @include('portal.partials.list-filter', ['placeholder' => 'Search customer, phone, reference or plan…', 'dateLabel' => 'Date', 'keep' => ['status']])
    <div class="table-wrap" style="border:1px solid var(--border);border-radius:14px;">
        <table class="data-table">
            <thead><tr><th>Date</th><th>Customer</th><th>Plan</th><th>Amount</th><th>Paid to</th><th>From number / Ref</th><th>Status</th><th></th></tr></thead>
            <tbody>
            @forelse ($payments as $p)
                <tr>
                    @php $when = $p->paid_at ?? $p->created_at; @endphp
                    <td>{{ $when->timezone($tz)->format('d M Y') }}<div class="hint">{{ $p->isManual() ? 'recorded '.$p->created_at->timezone($tz)->format('d M H:i') : $when->timezone($tz)->format('H:i') }}</div></td>
                    <td>
                        @if ($p->license?->appAccount)
                            <a href="{{ route('portal.customers.show', $p->license->appAccount) }}" data-turbo-frame="_top"><b>{{ $p->license->appAccount->username ?? $p->license->appAccount->phone }}</b></a>
                            <div class="hint">ends {{ $p->license->expires_at?->timezone($tz)->format('d M Y') ?? 'never' }}</div>
                        @else — @endif
                    </td>
                    <td>{{ $p->plan_name }}<div class="hint">+{{ $p->days }} days</div></td>
                    <td>
                        <b>{{ number_format((float) $p->amount, 2) }} {{ $p->currency }}</b>
                        @if ((float) $p->discount > 0)<div class="hint">price {{ number_format((float) $p->list_price, 2) }} − discount {{ number_format((float) $p->discount, 2) }}</div>@endif
                        @if ($p->isPartial())<div class="hint" style="color:var(--warning);font-weight:600;">Partial · {{ number_format($p->balanceDue(), 2) }} {{ $p->currency }} due</div>@endif
                        @if ($p->currency === 'USD')<div class="hint">≈ {{ number_format($settings->slsh($p->amount)) }} SLSH</div>@endif
                    </td>
                    <td>{{ $p->channel_name }}@if ($p->isManual())<div><span class="badge badge--muted">Manual</span></div>@if ($p->recordedBy)<div class="hint">by {{ $p->recordedBy->name }}</div>@endif @endif</td>
                    <td><span class="cell-mono">{{ $p->payer_phone ?: '—' }}</span>@if ($p->reference)<div class="hint">ref {{ $p->reference }}</div>@endif</td>
                    <td>
                        <span class="pill pill--{{ $p->status }}">{{ ucfirst($p->status) }}</span>
                        @if ($p->extended_to)<div class="hint">until {{ $p->extended_to->timezone($tz)->format('d M Y') }}</div>@elseif ($p->isManual() && ! $p->extends_license)<div class="hint">license not extended</div>@endif
                        @if ($p->admin_note)<div class="hint">{{ $p->admin_note }}</div>@endif
                    </td>
                    <td style="white-space:nowrap;text-align:right;">
                        @if ($p->status === 'pending')
                            <form action="{{ route('portal.billing.approve', $p) }}" method="post" style="display:inline;" onsubmit="return confirm('Money received? Approve and add {{ $p->days }} days.');">
                                @csrf<button class="btn btn--primary btn--tiny">Approve</button>
                            </form>
                            <form action="{{ route('portal.billing.reject', $p) }}" method="post" style="display:inline;" onsubmit="this.note.value = prompt('Reason (shown to the customer)', 'Payment not found') ?? ''; return this.note.value !== '';">
                                @csrf<input type="hidden" name="note"><button class="btn btn--secondary btn--tiny">Reject</button>
                            </form>
                        @endif
                    </td>
                </tr>
            @empty
                <tr><td colspan="8" class="hint" style="text-align:center;padding:2rem;">No {{ $status === 'all' ? '' : $status }} payments.</td></tr>
            @endforelse
            </tbody>
        </table>
    </div>
    <div style="margin-top:.75rem;">{{ $payments->links() }}</div>
</div>

<div class="bl-grid">
    {{-- Plans --}}
    <div class="card">
        <div class="bl-head">
            <div><h2>Plans</h2><p>Periods the customer can buy.</p></div>
            <button class="btn btn--primary btn--tiny" data-open-modal="m-plan-new">+ Add</button>
        </div>
        @forelse ($plans as $plan)
            <div class="bl-plan">
                <div class="bl-plan__days">{{ $plan->days }}<small>days</small></div>
                <div class="bl-plan__body">
                    <div class="bl-plan__name">{{ $plan->name }} @unless ($plan->is_active)<span class="pill pill--off">Hidden</span>@endunless</div>
                    <div class="bl-plan__price"><b>{{ number_format((float) $plan->price, 2) }} {{ $plan->currency }}</b> · ≈ {{ number_format($settings->slsh($plan->price)) }} SLSH</div>
                </div>
                <button class="btn btn--secondary btn--tiny" data-open-modal="m-plan-{{ $plan->id }}">Edit</button>
            </div>
        @empty
            <div class="bl-empty">No plans yet. Add “1 month · 30 days” to start.</div>
        @endforelse
    </div>

    {{-- Channels --}}
    <div class="card">
        <div class="bl-head">
            <div><h2>Pay to</h2><p>Merchants shown in the app with a Pay button.</p></div>
            <button class="btn btn--primary btn--tiny" data-open-modal="m-chan-new">+ Add</button>
        </div>
        @forelse ($channels as $ch)
            <div class="bl-chan">
                <div class="bl-chan__top">
                    <div><div class="bl-chan__name">{{ $ch->name }} @unless ($ch->is_active)<span class="pill pill--off">Hidden</span>@endunless</div><div class="bl-chan__co">{{ ucfirst($ch->company ?: '—') }}{{ $ch->account_name ? ' · '.$ch->account_name : '' }}</div></div>
                    <button class="btn btn--secondary btn--tiny" data-open-modal="m-chan-{{ $ch->id }}">Edit</button>
                </div>
                <div class="bl-chan__no">{{ $ch->account_number }}</div>
                @if ($ch->pay_code)<span class="bl-chan__code">{{ $ch->pay_code }}</span> <span class="hint">amount in {{ $ch->pay_currency ?: 'USD' }}</span>@endif
            </div>
        @empty
            <div class="bl-empty">No merchants yet. Add ZAAD or eDahab.</div>
        @endforelse
    </div>

    {{-- Rules --}}
    <div class="card">
        <div class="bl-head">
            <div><h2>Renewal rules</h2><p>Applies to every customer.</p></div>
            <button class="btn btn--secondary btn--tiny" data-open-modal="m-settings">Edit</button>
        </div>
        <dl class="bl-kv">
            <dt>Exchange rate</dt><dd>{{ number_format((float) $settings->slsh_rate) }} SLSH / $1</dd>
            <dt>Keeps sending after expiry</dt><dd>{{ $settings->grace_days }} day(s)</dd>
            <dt>Daily reminder starts</dt><dd>{{ $settings->reminder_days_before }} day(s) before</dd>
            <dt>Reminder time</dt><dd>{{ \Illuminate\Support\Str::of($settings->reminder_time)->substr(0, 5) }}</dd>
            <dt>Support phone</dt><dd>{{ $settings->support_phone ?: '—' }}</dd>
        </dl>
        <h3 style="font-size:.85rem;margin:1.4rem 0 .4rem;color:var(--text-secondary);text-transform:uppercase;letter-spacing:.06em;">Expiring soon</h3>
        @forelse ($expiring as $lic)
            <div class="bl-exp">
                <span>@if ($lic->appAccount)<a href="{{ route('portal.customers.show', $lic->appAccount) }}" data-turbo-frame="_top">{{ $lic->appAccount->username ?? $lic->appAccount->phone }}</a>@else License #{{ $lic->id }} @endif</span>
                <span class="pill {{ $lic->expires_at->isPast() ? 'pill--rejected' : 'pill--pending' }}">{{ $lic->expires_at->isPast() ? 'Expired '.$lic->expires_at->diffForHumans(null, true).' ago' : 'in '.$lic->expires_at->diffForHumans(null, true) }}</span>
            </div>
        @empty
            <div class="hint">Nobody is close to expiry.</div>
        @endforelse
    </div>
</div>

{{-- Modals --}}
@include('portal.partials.modal-record-payment')
@foreach ($plans->concat([null]) as $plan)
<div id="m-plan-{{ $plan?->id ?? 'new' }}" class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card" style="max-width:520px;">
        <div class="modal-head"><div><h2>{{ $plan ? 'Edit plan' : 'New plan' }}</h2><p>Days are added to the license end, or from today if it already ended.</p></div><button class="modal-close" data-close-modal>&times;</button></div>
        <form action="{{ route('portal.billing.plans.save') }}" method="post">
            @csrf
            <input type="hidden" name="id" value="{{ $plan?->id }}">
            <div class="form-grid form-grid--2">
                <div class="field field--full"><label>Name</label><input type="text" name="name" value="{{ $plan?->name }}" placeholder="1 month" required></div>
                <div class="field"><label>Days</label><input type="number" name="days" min="1" value="{{ $plan?->days ?? 30 }}" required></div>
                <div class="field"><label>Price</label><input type="number" step="0.01" min="0" name="price" value="{{ $plan?->price }}" placeholder="23.00" required><div class="hint">Shown in SLSH too, at {{ number_format((float) $settings->slsh_rate) }}/$1</div></div>
                <div class="field"><label>Currency</label><select name="currency">@foreach (['USD', 'SLSH'] as $c)<option @selected(($plan?->currency ?? 'USD') === $c)>{{ $c }}</option>@endforeach</select></div>
                <div class="field"><label>Order</label><input type="number" name="sort" value="{{ $plan?->sort ?? 0 }}"></div>
                <label class="check field--full"><input type="checkbox" name="is_active" value="1" @checked($plan?->is_active ?? true)> Show in the app</label>
            </div>
            <div class="modal-foot">
                @if ($plan)<button class="btn btn--danger" style="margin-right:auto;" formaction="{{ route('portal.billing.plans.delete', $plan) }}" formnovalidate onclick="return confirm('Remove this plan?');">Remove</button>@endif
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
                <button class="btn btn--primary">Save</button>
            </div>
        </form>
    </div>
</div>
@endforeach

@foreach ($channels->concat([null]) as $ch)
<div id="m-chan-{{ $ch?->id ?? 'new' }}" class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card" style="max-width:600px;">
        <div class="modal-head"><div><h2>{{ $ch ? 'Edit merchant' : 'New merchant' }}</h2><p>The app shows this card with a Pay button that dials the pay code.</p></div><button class="modal-close" data-close-modal>&times;</button></div>
        <form action="{{ route('portal.billing.channels.save') }}" method="post">
            @csrf
            <input type="hidden" name="id" value="{{ $ch?->id }}">
            <div class="form-grid form-grid--2">
                <div class="field"><label>Name</label><input type="text" name="name" value="{{ $ch?->name }}" placeholder="ZAAD" required></div>
                <div class="field"><label>Company</label><input type="text" name="company" value="{{ $ch?->company }}" placeholder="Telesom"></div>
                <div class="field"><label>Merchant number</label><input type="text" name="account_number" value="{{ $ch?->account_number }}" placeholder="457375" required></div>
                <div class="field"><label>Account name</label><input type="text" name="account_name" value="{{ $ch?->account_name }}" placeholder="optional"></div>
                <div class="field"><label>Pay code</label><input type="text" name="pay_code" value="{{ $ch?->pay_code }}" placeholder="*223*{MERCHANT}*{AMOUNT}#"><div class="hint">{MERCHANT} and {AMOUNT} are filled in</div></div>
                <div class="field"><label>Amount in</label><select name="pay_currency">@foreach (['USD', 'SLSH'] as $c)<option @selected(($ch?->pay_currency ?? 'USD') === $c)>{{ $c }}</option>@endforeach</select></div>
                <div class="field field--full"><label>Instructions (optional)</label><textarea name="instructions" rows="2" placeholder="Shown under the card">{{ $ch?->instructions }}</textarea></div>
                <div class="field"><label>Order</label><input type="number" name="sort" value="{{ $ch?->sort ?? 0 }}"></div>
                <label class="check" style="align-self:end;padding-bottom:.7rem;"><input type="checkbox" name="is_active" value="1" @checked($ch?->is_active ?? true)> Show in the app</label>
            </div>
            <div class="modal-foot">
                @if ($ch)<button class="btn btn--danger" style="margin-right:auto;" formaction="{{ route('portal.billing.channels.delete', $ch) }}" formnovalidate onclick="return confirm('Remove this merchant?');">Remove</button>@endif
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
                <button class="btn btn--primary">Save</button>
            </div>
        </form>
    </div>
</div>
@endforeach

<div id="m-settings" class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card" style="max-width:600px;">
        <div class="modal-head"><div><h2>Renewal rules</h2><p>Phones pick up changes at their next license refresh.</p></div><button class="modal-close" data-close-modal>&times;</button></div>
        <form action="{{ route('portal.billing.settings.save') }}" method="post">
            @csrf
            <div class="form-grid form-grid--2">
                <div class="field"><label>Exchange rate (SLSH per $1)</label><input type="number" step="0.01" min="1" name="slsh_rate" value="{{ $settings->slsh_rate }}" required></div>
                <div class="field"><label>Support phone</label><input type="text" name="support_phone" value="{{ $settings->support_phone }}" placeholder="optional"></div>
                <div class="field"><label>Keep sending after expiry (days)</label><input type="number" min="0" max="60" name="grace_days" value="{{ $settings->grace_days }}" required></div>
                <div class="field"><label>Start daily reminder (days before)</label><input type="number" min="0" max="60" name="reminder_days_before" value="{{ $settings->reminder_days_before }}" required></div>
                <div class="field"><label>Reminder time (phone's time)</label><input type="time" name="reminder_time" value="{{ \Illuminate\Support\Str::of($settings->reminder_time)->substr(0, 5) }}" required></div>
            </div>
            <div class="modal-foot">
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
                <button class="btn btn--primary">Save</button>
            </div>
        </form>
    </div>
</div>
@endsection
