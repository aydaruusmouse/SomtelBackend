@extends('portal.layout')

@section('title', 'Agents')

@section('content')
<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-end;justify-content:space-between;gap:1rem;">
    <div>
        <h1>Agents</h1>
        <p>Field agents who market the app. Each customer they create is marked with their unique code.</p>
    </div>
    <button type="button" class="btn btn--primary" data-open-modal="modal-new-agent">+ New agent</button>
</div>

@include('portal.partials.list-filter', ['placeholder' => 'Search name, phone, email or code…', 'dateLabel' => 'Created'])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead>
                <tr>
                    <th>Name</th>
                    <th>Mark code</th>
                    <th>Phone</th>
                    <th>Email</th>
                    <th>Exchange commission</th>
                    <th>Customers</th>
                    <th>Status</th>
                    <th style="width:11rem;">Actions</th>
                </tr>
            </thead>
            <tbody>
                @forelse($agents as $agent)
                    <tr>
                        <td>{{ $agent->name }}</td>
                        <td><span class="cell-mono">{{ $agent->code }}</span></td>
                        <td><span class="cell-mono">{{ $agent->phone }}</span></td>
                        <td>{{ $agent->email }}</td>
                        <td><span class="cell-mono">{{ number_format((float) $agent->exchange_commission, 2) }}%</span></td>
                        <td><span class="badge badge--muted">{{ $agent->customers_count }}</span></td>
                        <td>
                            @if($agent->is_active)
                                <span class="badge badge--ok">Active</span>
                            @else
                                <span class="badge" style="background:var(--danger-bg);color:#b91c1c;">Disabled</span>
                            @endif
                        </td>
                        <td class="cell-actions">
                            <button type="button" class="btn btn--secondary btn--tiny"
                                data-open-modal="modal-edit-agent"
                                data-edit-action="{{ route('portal.agents.update', $agent) }}"
                                data-name="{{ $agent->name }}"
                                data-phone="{{ $agent->phone }}"
                                data-email="{{ $agent->email }}"
                                data-exchange_commission="{{ number_format((float) $agent->exchange_commission, 2, '.', '') }}">Edit</button>
                            <a href="{{ route('portal.agents.show', $agent) }}" class="link-arrow">Open</a>
                        </td>
                    </tr>
                @empty
                    <tr>
                        <td colspan="8" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            No agents yet. Register one so they can mark app sales.
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

@if($agents->hasPages())
    <div class="pagination-bar">
        @if($agents->onFirstPage())
            <span>← Previous</span>
        @else
            <a href="{{ $agents->previousPageUrl() }}">← Previous</a>
        @endif
        @if($agents->hasMorePages())
            <a href="{{ $agents->nextPageUrl() }}">Next →</a>
        @else
            <span>Next →</span>
        @endif
    </div>
@endif

@include('portal.partials.modal-new-agent')
@include('portal.partials.modal-edit-agent')
@endsection
