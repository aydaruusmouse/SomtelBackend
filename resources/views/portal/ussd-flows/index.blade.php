@extends('portal.layout')

@section('title', 'USSD flows')

@section('content')
<style>
    .flow-badge { font-size:.72rem; padding:.12rem .5rem; border-radius:999px; background:#f1f5f9; color:#475569; border:1px solid #e2e8f0; }
    .flow-badge--short { background:#ecfdf5; color:#047857; border-color:#a7f3d0; }
    .flow-badge--long { background:#eff6ff; color:#1d4ed8; border-color:#bfdbfe; }
</style>
<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-end;justify-content:space-between;gap:1rem;">
    <div>
        <h1>USSD flows</h1>
        <p>Transfer automations every phone downloads. Build one for a new Telesom code; customers pick it in
            Configure → Transfer method → Other USSD. Bank transfer and Phone number stay built into the app.</p>
    </div>
    <a href="{{ route('portal.ussd-flows.create', ['company' => $company]) }}" data-turbo-frame="_top" class="btn btn--primary">+ New {{ \Illuminate\Support\Str::before($companies[$company]['label'] ?? $company, ' (') }} flow</a>
</div>

<style>
    .flow-tabs { display:flex; gap:.25rem; border-bottom:1px solid var(--border, #e5e7eb); margin-bottom:1rem; }
    .flow-tab { padding:.65rem 1.1rem; border-bottom:3px solid transparent; margin-bottom:-1px; color:var(--text-secondary, #64748b); font-weight:600; text-decoration:none; }
    .flow-tab:hover { color:var(--text-primary, #0f172a); }
    .flow-tab.is-active { color:var(--text-primary, #0f172a); border-bottom-color:#0ea5e9; }
    .flow-tab .count { display:inline-block; min-width:1.4rem; margin-left:.4rem; padding:0 .4rem; border-radius:999px; background:#e2e8f0; font-size:.75rem; text-align:center; }
    .flow-tab.is-active .count { background:#0ea5e9; color:#fff; }
</style>
<nav class="flow-tabs">
    @foreach ($companies as $key => $c)
        <a href="{{ route('portal.ussd-flows.index', array_merge(request()->only(['q', 'from', 'to']), ['company' => $key])) }}" class="flow-tab {{ $company === $key ? 'is-active' : '' }}">
            {{ $c['label'] ?? $key }}<span class="count">{{ $counts[$key] ?? 0 }}</span>
        </a>
    @endforeach
</nav>

@include('portal.partials.list-filter', ['placeholder' => 'Search flow name, key or steps…', 'dateLabel' => 'Created', 'keep' => ['company']])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead>
                <tr>
                    <th>Name</th>
                    <th>Key</th>
                    <th>Steps</th>
                    <th>Confirmed by</th>
                    <th>Status</th>
                    <th style="width:14rem;">Actions</th>
                </tr>
            </thead>
            <tbody>
                @forelse($flows as $flow)
                    <tr>
                        <td>
                            {{ $flow->name }}
                            <div style="margin-top:.3rem;display:flex;gap:.3rem;flex-wrap:wrap;">
                                <span class="flow-badge">{{ $flow->balanceScript() === '' ? 'Built-in balance' : ucfirst($flow->balanceMode()).' balance' }}</span>
                                <span class="flow-badge flow-badge--{{ $flow->transferMode() }}">{{ ucfirst($flow->transferMode()) }} transfer</span>
                            </div>
                            @if($flow->description)
                                <div class="cell-sub">{{ $flow->description }}</div>
                            @endif
                        </td>
                        <td><span class="cell-mono">{{ $flow->key }}</span></td>
                        <td><span class="cell-mono">{{ implode(' → ', $flow->previewLines()) }}</span></td>
                        <td class="cell-sub">
                            @php
                                $words = array_merge(\App\Models\UssdFlow::wordList($flow->success_words), \App\Models\UssdFlow::wordList($flow->sms_words));
                            @endphp
                            {{ $words ? implode(', ', $words) : 'built-in receipt words' }}
                        </td>
                        <td>
                            @if($flow->is_active)
                                <span class="badge badge--ok">On</span>
                            @else
                                <span class="badge badge--muted">Off</span>
                            @endif
                        </td>
                        <td class="cell-actions">
                            <div class="btn-row" style="margin:0;">
                                <a href="{{ route('portal.ussd-flows.edit', $flow) }}" data-turbo-frame="_top" class="btn btn--secondary btn--tiny">Edit</a>
                                <form action="{{ route('portal.ussd-flows.toggle-active', $flow) }}" method="post" style="margin:0;">
                                    @csrf
                                    <button type="submit" class="btn btn--secondary btn--tiny">{{ $flow->is_active ? 'Turn off' : 'Turn on' }}</button>
                                </form>
                                <form action="{{ route('portal.ussd-flows.destroy', $flow) }}" method="post" style="margin:0;"
                                    onsubmit="return confirm('Delete this flow? Phones using it stop sending until another method is chosen.');">
                                    @csrf
                                    @method('DELETE')
                                    <button type="submit" class="btn btn--danger btn--tiny">Delete</button>
                                </form>
                            </div>
                        </td>
                    </tr>
                @empty
                    <tr>
                        <td colspan="6" style="text-align:center;padding:2.5rem;color:var(--text-secondary);">
                            No {{ $companies[$company]['label'] ?? $company }} flows yet.
                            <a href="{{ route('portal.ussd-flows.create', ['company' => $company]) }}">Create one</a>.
                        </td>
                    </tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>
@endsection
