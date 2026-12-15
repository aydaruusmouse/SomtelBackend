@extends('portal.layout')

@section('title', $agent->name)

@section('content')
<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-start;justify-content:space-between;gap:1rem;">
    <div>
    <h1>{{ $agent->name }}</h1>
    <p>
        Mark code <span class="cell-mono">{{ $agent->code }}</span>
        · {{ $agent->phone }}
        · {{ $agent->email }}
        · Exchange commission <span class="cell-mono">{{ number_format((float) $agent->exchange_commission, 2) }}%</span>
        @if($agent->is_active)
            · <span class="badge badge--ok">Active</span>
        @else
            · <span class="badge" style="background:var(--danger-bg);color:#b91c1c;">Disabled</span>
        @endif
    </p>
    </div>
    <button type="button" class="btn btn--secondary btn--tiny"
        data-open-modal="modal-edit-agent"
        data-edit-action="{{ route('portal.agents.update', $agent) }}"
        data-name="{{ $agent->name }}"
        data-phone="{{ $agent->phone }}"
        data-email="{{ $agent->email }}"
        data-exchange_commission="{{ number_format((float) $agent->exchange_commission, 2, '.', '') }}">Edit agent</button>
</div>

@if(session('plain_agent_password'))
    <div class="flash flash--warn" style="margin-bottom:1.5rem;">
        <strong style="display:block;margin-bottom:0.75rem;">Share with the agent once</strong>
        <div class="secret-box" style="margin-top:0;background:#fffbeb;border-style:solid;">
            <div><strong>Sign-in URL</strong></div>
            {{ url('/agent/login') }}
            <div style="margin:1rem 0 0.5rem;"><strong>Email</strong></div>
            {{ $agent->email }}
            <div style="margin:1rem 0 0.5rem;"><strong>Password</strong></div>
            {{ session('plain_agent_password') }}
            <div style="margin:1rem 0 0.5rem;"><strong>Mark code</strong></div>
            {{ $agent->code }}
        </div>
    </div>
@endif

<div class="stat-grid">
    <div class="stat-card">
        <div class="stat-value">{{ $agent->customers_count }}</div>
        <div class="stat-label">Marked customers</div>
    </div>
    <div class="stat-card">
        <div class="stat-value">{{ number_format((float) $agent->exchange_commission, 2) }}%</div>
        <div class="stat-label">Exchange commission</div>
    </div>
</div>

<form action="{{ route('portal.agents.toggle-active', $agent) }}" method="post" style="margin-bottom:1.25rem;">
    @csrf
    <button type="submit" class="btn {{ $agent->is_active ? 'btn--danger' : 'btn--primary' }}">
        {{ $agent->is_active ? 'Disable agent' : 'Enable agent' }}
    </button>
</form>

@include('portal.partials.list-filter', ['placeholder' => 'Search customer, exchange # or phone…', 'dateLabel' => 'Created'])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table data-table--customers">
            <thead>
                <tr>
                    <th class="col-data">Username</th>
                    <th class="col-data">Phone</th>
                    <th class="col-data">Exchange #</th>
                    <th class="col-status">Status</th>
                    <th class="col-remaining">Remaining</th>
                    <th class="col-actions">Actions</th>
                </tr>
            </thead>
            <tbody>
                @forelse($customers as $account)
                    @php $license = $account->primaryLicense(); @endphp
                    <tr>
                        <td class="col-data">{{ $account->username ?: '—' }}</td>
                        <td class="col-data"><span class="cell-mono">{{ $account->phone }}</span></td>
                        <td class="col-data"><span class="cell-mono">{{ $account->exchange_number ?: '—' }}</span></td>
                        <td class="col-status">@include('portal.partials.license-status', ['account' => $account])</td>
                        <td class="col-remaining">{{ $license?->remainingDaysLabel() ?? '—' }}</td>
                        <td class="col-actions cell-actions">
                            <button type="button" class="btn btn--secondary btn--tiny"
                                data-open-modal="modal-edit-customer"
                                data-edit-action="{{ route('portal.customers.update', $account) }}"
                                data-username="{{ $account->username }}"
                                data-exchange_number="{{ $account->exchange_number }}"
                                data-phone="{{ $account->phone }}"
                                data-agent_id="{{ $account->agent_id }}">Edit</button>
                            <a href="{{ route('portal.customers.show', $account) }}" class="link-arrow">Open</a>
                        </td>
                    </tr>
                @empty
                    <tr>
                        <td colspan="6" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            This agent has not marked any customers yet.
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

@if($customers->hasPages())
    <div class="pagination-bar">
        @if($customers->onFirstPage())
            <span>← Previous</span>
        @else
            <a href="{{ $customers->previousPageUrl() }}">← Previous</a>
        @endif
        @if($customers->hasMorePages())
            <a href="{{ $customers->nextPageUrl() }}">Next →</a>
        @else
            <span>Next →</span>
        @endif
    </div>
@endif

<div class="btn-row">
    <a href="{{ route('portal.agents.index') }}" class="btn btn--secondary">← All agents</a>
</div>

@include('portal.partials.modal-edit-customer', [
    'updateRoute' => 'portal.customers.update',
    'includeAgent' => true,
    'agents' => $agents,
])
@include('portal.partials.modal-edit-agent')
@endsection
