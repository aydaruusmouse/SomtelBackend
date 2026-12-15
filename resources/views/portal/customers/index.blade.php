@extends('portal.layout')

@section('title', 'Customers')

@section('content')
<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-end;justify-content:space-between;gap:1rem;">
    <div>
        <h1>Customers</h1>
        <p>Each row is an app user. License keys are revealed only on the detail page right after creation.</p>
    </div>
    <button type="button" class="btn btn--primary" data-open-modal="modal-new-customer">+ New customer</button>
</div>

@include('portal.partials.list-filter', ['placeholder' => 'Search name, exchange #, phone or agent…', 'dateLabel' => 'Created'])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table data-table--customers">
            <thead>
                <tr>
                    <th class="col-data">Username</th>
                    <th class="col-data">Exchange #</th>
                    <th class="col-data">Phone</th>
                    <th class="col-data">Agent</th>
                    <th class="col-status">Status</th>
                    <th class="col-remaining">Remaining</th>
                    <th class="col-actions">Actions</th>
                </tr>
            </thead>
            <tbody>
                @forelse($accounts as $account)
                    @php $license = $account->primaryLicense(); @endphp
                    <tr>
                        <td class="col-data">{{ $account->username ?: '—' }}</td>
                        <td class="col-data"><span class="cell-mono">{{ $account->exchange_number ?: '—' }}</span></td>
                        <td class="col-data"><span class="cell-mono">{{ $account->phone }}</span></td>
                        <td class="col-agent">
                            @if($account->agent)
                                <a href="{{ route('portal.agents.show', $account->agent) }}">{{ $account->agent->name }}</a>
                                <span class="badge badge--muted" style="margin-left:0.35rem;">{{ $account->agent->code }}</span>
                            @else
                                <span style="color:var(--text-secondary);">—</span>
                            @endif
                        </td>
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
                        <td colspan="7" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            No customers yet. Create one to issue the first license.
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

@if($accounts->hasPages())
    <div class="pagination-bar">
        @if($accounts->onFirstPage())
            <span>← Previous</span>
        @else
            <a href="{{ $accounts->previousPageUrl() }}">← Previous</a>
        @endif
        @if($accounts->hasMorePages())
            <a href="{{ $accounts->nextPageUrl() }}">Next →</a>
        @else
            <span>Next →</span>
        @endif
    </div>
@endif

@include('portal.partials.modal-new-customer', [
    'action' => route('portal.customers.store'),
    'includeAgent' => true,
    'agents' => $agents,
])
@include('portal.partials.modal-edit-customer', [
    'updateRoute' => 'portal.customers.update',
    'includeAgent' => true,
    'agents' => $agents,
])
@endsection
