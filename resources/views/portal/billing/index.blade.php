@extends('portal.layout')

@section('title', 'Billing')

@section('content')
<style>
    .bill-tabs { display:flex; gap:.25rem; border-bottom:1px solid var(--border, #e5e7eb); margin-bottom:1rem; }
    .bill-tab { padding:.6rem 1rem; border-bottom:3px solid transparent; margin-bottom:-1px; color:#64748b; font-weight:600; text-decoration:none; }
    .bill-tab.is-active { color:#0f172a; border-bottom-color:#0ea5e9; }
    .bill-grid { display:grid; grid-template-columns:repeat(auto-fit,minmax(22rem,1fr)); gap:1rem; margin-top:1.25rem; }
    .bill-row { display:flex; gap:.5rem; flex-wrap:wrap; align-items:flex-end; }
    .bill-row .field { margin:0; }
    .bill-row input, .bill-row textarea { min-width:0; }
    .pill { font-size:.72rem; padding:.1rem .5rem; border-radius:999px; border:1px solid #e2e8f0; background:#f1f5f9; }
    .pill--pending { background:#fffbeb; color:#b45309; border-color:#fde68a; }
    .pill--approved { background:#ecfdf5; color:#047857; border-color:#a7f3d0; }
    .pill--rejected { background:#fef2f2; color:#b91c1c; border-color:#fecaca; }
</style>

<div class="page-header">
    <h1>Billing</h1>
    <p>Customers pay through a channel below, then enter the transaction ID in the app. Check it against your
        account and approve: the license is extended by the plan's days and the phone picks it up within minutes.</p>
</div>

@if (session('status'))<div class="alert alert--success">{{ session('status') }}</div>@endif

<nav class="bill-tabs">
    @foreach (['pending' => 'Pending ('.$pendingCount.')', 'approved' => 'Approved', 'rejected' => 'Rejected', 'all' => 'All'] as $key => $label)
        <a href="{{ route('portal.billing.index', ['status' => $key]) }}" class="bill-tab {{ $status === $key ? 'is-active' : '' }}">{{ $label }}</a>
    @endforeach
</nav>

<div class="card card--flush">
    <table class="data-table">
        <thead><tr><th>Date</th><th>Customer</th><th>Plan</th><th>Amount</th><th>Channel</th><th>Transaction ID</th><th>Payer</th><th>Status</th><th></th></tr></thead>
        <tbody>
        @forelse ($payments as $p)
            <tr>
                <td>{{ $p->created_at->format('Y-m-d H:i') }}</td>
                <td>
                    @if ($p->license?->appAccount)
                        <a href="{{ route('portal.customers.show', $p->license->appAccount) }}" data-turbo-frame="_top">{{ $p->license->appAccount->username ?? $p->license->appAccount->phone }}</a>
                        <div class="hint">ends {{ $p->license->expires_at?->format('Y-m-d') ?? 'never' }}</div>
                    @else — @endif
                </td>
                <td>{{ $p->plan_name }} ({{ $p->days }}d)</td>
                <td>{{ number_format((float) $p->amount, 2) }} {{ $p->currency }}</td>
                <td>{{ $p->channel_name }}</td>
                <td><code>{{ $p->reference }}</code></td>
                <td>{{ $p->payer_phone ?: '—' }}</td>
                <td>
                    <span class="pill pill--{{ $p->status }}">{{ ucfirst($p->status) }}</span>
                    @if ($p->extended_to)<div class="hint">to {{ $p->extended_to->format('Y-m-d') }}</div>@endif
                    @if ($p->admin_note)<div class="hint">{{ $p->admin_note }}</div>@endif
                </td>
                <td style="white-space:nowrap;">
                    @if ($p->status === 'pending')
                        <form action="{{ route('portal.billing.approve', $p) }}" method="post" style="display:inline;" onsubmit="return confirm('Approve and add {{ $p->days }} days?');">
                            @csrf<button class="btn btn--primary btn--sm">Approve</button>
                        </form>
                        <form action="{{ route('portal.billing.reject', $p) }}" method="post" style="display:inline;" onsubmit="this.note.value = prompt('Reason (shown to the customer)', 'Transaction not found') ?? ''; return this.note.value !== '';">
                            @csrf<input type="hidden" name="note"><button class="btn btn--danger btn--sm">Reject</button>
                        </form>
                    @endif
                </td>
            </tr>
        @empty
            <tr><td colspan="9" class="hint" style="text-align:center;padding:1.5rem;">No payments here.</td></tr>
        @endforelse
        </tbody>
    </table>
</div>
<div style="margin-top:.75rem;">{{ $payments->links() }}</div>

<div class="card" style="margin-top:1.25rem;">
    <h2 style="margin-top:0;">Renewal settings</h2>
    <form action="{{ route('portal.billing.settings.save') }}" method="post" class="bill-row">
        @csrf
        <div class="field" style="flex:1 1 9rem;"><label>SLSH rate (SLSH per $1)</label><input type="number" step="0.01" min="1" name="slsh_rate" value="{{ $settings->slsh_rate }}" required></div>
        <div class="field" style="flex:1 1 9rem;"><label>Grace days after expiry (still sending)</label><input type="number" min="0" max="60" name="grace_days" value="{{ $settings->grace_days }}" required></div>
        <div class="field" style="flex:1 1 9rem;"><label>Daily reminder starts N days before expiry</label><input type="number" min="0" max="60" name="reminder_days_before" value="{{ $settings->reminder_days_before }}" required></div>
        <div class="field" style="flex:1 1 9rem;"><label>Reminder time (phone's local time)</label><input type="time" name="reminder_time" value="{{ $settings->reminder_time }}" required></div>
        <div class="field" style="flex:1 1 9rem;"><label>Support phone (optional)</label><input name="support_phone" value="{{ $settings->support_phone }}"></div>
        <button class="btn btn--primary">Save</button>
    </form>
</div>

<div class="bill-grid">
    <div class="card">
        <h2 style="margin-top:0;">Plans</h2>
        <p class="hint">What the customer can buy in the app. Days are added to the license end (or from today if it already ended).</p>
        @foreach ($plans->concat([null]) as $plan)
            <form action="{{ route('portal.billing.plans.save') }}" method="post" class="bill-row" style="padding:.6rem 0;border-top:1px solid #eef2f7;">
                @csrf
                <input type="hidden" name="id" value="{{ $plan?->id }}">
                <div class="field" style="flex:2 1 8rem;"><label>Name</label><input name="name" value="{{ $plan?->name }}" placeholder="1 month" required></div>
                <div class="field" style="flex:1 1 4rem;"><label>Days</label><input type="number" name="days" min="1" value="{{ $plan?->days ?? 30 }}" required></div>
                <div class="field" style="flex:1 1 5rem;"><label>Price{{ $plan ? ' ≈ '.number_format($settings->slsh($plan->price)).' SLSH' : '' }}</label><input type="number" step="0.01" min="0" name="price" value="{{ $plan?->price }}" required></div>
                <div class="field" style="flex:1 1 4rem;"><label>Currency</label><input name="currency" value="{{ $plan?->currency ?? 'USD' }}" required></div>
                <div class="field" style="flex:0 1 3.5rem;"><label>Order</label><input type="number" name="sort" value="{{ $plan?->sort ?? 0 }}"></div>
                <label style="display:flex;gap:.3rem;align-items:center;"><input type="checkbox" name="is_active" value="1" @checked($plan?->is_active ?? true)> Active</label>
                <button class="btn {{ $plan ? '' : 'btn--primary' }}">{{ $plan ? 'Save' : '+ Add plan' }}</button>
            </form>
            @if ($plan)
                <form action="{{ route('portal.billing.plans.delete', $plan) }}" method="post" onsubmit="return confirm('Remove this plan?');" style="margin:-.3rem 0 .3rem;">
                    @csrf<button class="btn btn--sm btn--danger">Remove</button>
                </form>
            @endif
        @endforeach
    </div>

    <div class="card">
        <h2 style="margin-top:0;">Payment channels</h2>
        <p class="hint">Where customers send the money (e.g. eDahab, Zaad, Somtel merchant). Shown in the app with these details.</p>
        @foreach ($channels->concat([null]) as $ch)
            <form action="{{ route('portal.billing.channels.save') }}" method="post" class="bill-row" style="padding:.6rem 0;border-top:1px solid #eef2f7;">
                @csrf
                <input type="hidden" name="id" value="{{ $ch?->id }}">
                <div class="field" style="flex:1 1 7rem;"><label>Name</label><input name="name" value="{{ $ch?->name }}" placeholder="eDahab" required></div>
                <div class="field" style="flex:1 1 6rem;"><label>Company</label><input name="company" value="{{ $ch?->company }}" placeholder="somtel"></div>
                <div class="field" style="flex:1 1 7rem;"><label>Account / merchant no.</label><input name="account_number" value="{{ $ch?->account_number }}" required></div>
                <div class="field" style="flex:1 1 7rem;"><label>Account name</label><input name="account_name" value="{{ $ch?->account_name }}"></div>
                <div class="field" style="flex:2 1 12rem;"><label>Pay code (optional, {MERCHANT} {AMOUNT})</label><input name="pay_code" value="{{ $ch?->pay_code }}" placeholder="*773*{MERCHANT}*{AMOUNT}#"></div>
                <div class="field" style="flex:0 1 6rem;"><label>Amount in</label>
                    <select name="pay_currency">
                        @foreach (['USD', 'SLSH'] as $cur)<option value="{{ $cur }}" @selected(($ch?->pay_currency ?? 'USD') === $cur)>{{ $cur }}</option>@endforeach
                    </select>
                </div>
                <div class="field" style="flex:1 1 100%;"><label>Instructions</label><textarea name="instructions" rows="2" placeholder="Dial *110*... then enter the merchant number">{{ $ch?->instructions }}</textarea></div>
                <div class="field" style="flex:0 1 3.5rem;"><label>Order</label><input type="number" name="sort" value="{{ $ch?->sort ?? 0 }}"></div>
                <label style="display:flex;gap:.3rem;align-items:center;"><input type="checkbox" name="is_active" value="1" @checked($ch?->is_active ?? true)> Active</label>
                <button class="btn {{ $ch ? '' : 'btn--primary' }}">{{ $ch ? 'Save' : '+ Add channel' }}</button>
            </form>
            @if ($ch)
                <form action="{{ route('portal.billing.channels.delete', $ch) }}" method="post" onsubmit="return confirm('Remove this channel?');" style="margin:-.3rem 0 .3rem;">
                    @csrf<button class="btn btn--sm btn--danger">Remove</button>
                </form>
            @endif
        @endforeach
    </div>
</div>
@endsection
