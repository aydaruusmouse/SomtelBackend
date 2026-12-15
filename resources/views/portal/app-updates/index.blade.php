@extends('portal.layout')

@section('title', 'App updates')

@section('content')
<div class="page-header">
    <h1>App updates</h1>
    <p>Who is offered the published Nasiye release. A new release starts with <strong>test clients only</strong>;
        when they confirm it works, switch it to <strong>everyone</strong>. Everyone else keeps getting the newest release that is open to everyone. If clients raise a concern, <strong>pause</strong> it — phones then get the previous open release instead; to stop all updates, pause that one too.
        Phones that already installed a release keep it (Android can’t go back to an older version).</p>
</div>

@php
    $modeLabel = ['testers' => 'Test clients only', 'everyone' => 'Everyone', 'paused' => 'Paused'];
    $modeBadge = ['testers' => 'badge--warn', 'everyone' => 'badge--ok', 'paused' => 'badge--danger'];
@endphp

@if(! $release)
    <div class="card">
        <p style="margin:0;">No release is published. Run <span class="cell-mono">tools/make_update.sh</span> and put
            <span class="cell-mono">latest.json</span> in <span class="cell-mono">license-server/resources/updates/</span>.</p>
    </div>
@else
    <div class="stat-grid">
        <div class="stat-card {{ $mode === 'paused' ? 'stat-card--danger' : ($mode === 'everyone' ? 'stat-card--ok' : 'stat-card--warn') }}">
            <div class="stat-value">{{ $release['versionName'] }}</div>
            <div class="stat-label">Published release</div>
            <div class="stat-delta">versionCode {{ $release['versionCode'] }} · {{ ! empty($release['mandatory']) ? 'mandatory' : 'optional' }}</div>
        </div>
        <div class="stat-card">
            <div class="stat-value">{{ $onRelease }} / {{ $total }}</div>
            <div class="stat-label">Phones on this release</div>
            <div class="stat-delta">from the phones’ last report</div>
        </div>
        <div class="stat-card">
            <div class="stat-value">{{ $testerCount }}</div>
            <div class="stat-label">Test clients</div>
            <div class="stat-delta">get new releases first</div>
        </div>
    </div>

    <div class="card" style="max-width:860px;">
        <p style="margin-top:0;">
            Offered to: <span class="badge {{ $modeBadge[$mode] }}">{{ $modeLabel[$mode] }}</span>
            @if($rollout)
                <span class="cell-sub">since {{ $rollout->updated_at->format('M j, H:i') }}@if($rollout->updatedBy) by {{ $rollout->updatedBy->name }}@endif</span>
            @endif
        </p>
        <p>
            Clients who aren’t test clients get:
            @if($everyoneGets !== '')
                <strong>{{ $everyoneGets }}</strong>
                @if($everyoneGets !== $release['versionName'])
                    <span class="cell-sub">(an older release — pause it below in “All releases” to stop all updates)</span>
                @endif
            @else
                <strong>no update</strong>
            @endif
        </p>
        @if($rollout?->note)
            <p><strong>Note:</strong> {{ $rollout->note }}</p>
        @endif
        @if(! empty($release['notes']))
            <p><strong>Release notes:</strong> {{ $release['notes'] }}</p>
        @endif
        <p class="cell-sub">APK: <span class="cell-mono">{{ $release['url'] }}</span>
            @if($apkExists) <span class="badge badge--ok">uploaded</span> @else <span class="badge badge--warn">file missing</span> @endif
        </p>
        @if($mode === 'testers' && $testerCount === 0)
            <p class="cell-sub"><span class="badge badge--warn">No test clients</span> Nobody gets this release until you mark test clients below.</p>
        @endif

        <form action="{{ route('portal.app-updates.mode') }}" method="post" style="margin:0;">
            @csrf
            <input type="hidden" name="version_code" value="{{ $release['versionCode'] }}">
            <div class="field">
                <label for="note">Note (optional)</label>
                <input id="note" type="text" name="note" maxlength="255" placeholder="Testing with 3 clients / Clients report balance check not working">
            </div>
            <div class="btn-row">
                @if($mode !== 'testers')
                    <button type="submit" name="mode" value="testers" class="btn btn--secondary"
                        onclick="return confirm('Offer {{ $release['versionName'] }} to test clients only?');">Test clients only</button>
                @endif
                @if($mode !== 'everyone')
                    <button type="submit" name="mode" value="everyone" class="btn btn--primary"
                        onclick="return confirm('Offer {{ $release['versionName'] }} to every phone?');">Release to everyone</button>
                @endif
                @if($mode !== 'paused')
                    <button type="submit" name="mode" value="paused" class="btn btn--danger"
                        onclick="return confirm('Pause {{ $release['versionName'] }}? No phone will be offered it.');">Pause</button>
                @endif
            </div>
        </form>
    </div>
@endif

<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead><tr><th>All releases</th><th>Offered to</th><th>Note</th><th>APK</th><th style="width:22rem;"></th></tr></thead>
            <tbody>
                @foreach($allReleases as $code => $r)
                    <tr>
                        <td>{{ $r['release']['versionName'] }} <span class="cell-sub">({{ $code }})</span></td>
                        <td>
                            <span class="badge {{ $modeBadge[$r['mode']] }}">{{ $modeLabel[$r['mode']] }}</span>
                            @if($r['rollout'])
                                <div class="cell-sub">{{ $r['rollout']->updated_at->format('M j, H:i') }}@if($r['rollout']->updatedBy) · {{ $r['rollout']->updatedBy->name }}@endif</div>
                            @endif
                        </td>
                        <td>{{ $r['rollout']?->note ?: '—' }}</td>
                        <td>@if($r['apkExists']) <span class="badge badge--ok">uploaded</span> @else <span class="badge badge--warn">missing</span> @endif</td>
                        <td class="cell-actions">
                            <form action="{{ route('portal.app-updates.mode') }}" method="post" style="margin:0;">
                                @csrf
                                <input type="hidden" name="version_code" value="{{ $code }}">
                                <div class="btn-row" style="margin:0;">
                                    @foreach(['testers' => 'Test clients', 'everyone' => 'Everyone', 'paused' => 'Pause'] as $m => $label)
                                        @if($r['mode'] !== $m)
                                            <button type="submit" name="mode" value="{{ $m }}" class="btn {{ $m === 'paused' ? 'btn--danger' : 'btn--secondary' }} btn--tiny"
                                                onclick="return confirm('{{ $r['release']['versionName'] }}: {{ $modeLabel[$m] }}?');">{{ $label }}</button>
                                        @endif
                                    @endforeach
                                </div>
                            </form>
                        </td>
                    </tr>
                @endforeach
            </tbody>
        </table>
    </div>
</div>

@include('portal.partials.list-filter', ['placeholder' => 'Search customer, exchange # or phone…', 'dateLabel' => 'Joined'])
<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead>
                <tr><th>Customer</th><th>Phone</th><th>App on their phone</th><th>Offered</th><th>Test client</th><th style="width:10rem;"></th></tr>
            </thead>
            <tbody>
                @forelse($customers as $c)
                    @php $dev = $customerVersion->get($c->id); @endphp
                    <tr>
                        <td>{{ $c->username ?: '—' }}@if($c->exchange_number) <span class="cell-sub">#{{ $c->exchange_number }}</span>@endif</td>
                        <td class="cell-mono">{{ $c->phone }}</td>
                        <td>
                            @if($dev)
                                {{ $dev->app_version }}
                                @if($c->update_tester && $dev->app_version_code < 25)
                                    <div class="cell-sub">older app: recognised by its network while Nasiye is on</div>
                                @endif
                            @else
                                <span class="cell-sub">—</span>
                            @endif
                        </td>
                        <td>
                            @php $offer = $offeredTo[$c->id] ?? ''; @endphp
                            @if($offer === '')
                                <span class="cell-sub">nothing</span>
                            @elseif($dev && $offer === $dev->app_version)
                                <span class="cell-sub">{{ $offer }} (has it)</span>
                            @else
                                {{ $offer }}
                            @endif
                        </td>
                        <td>
                            @if($c->update_tester)
                                <span class="badge badge--warn">Test client</span>
                            @else
                                <span class="badge badge--muted">No</span>
                            @endif
                        </td>
                        <td class="cell-actions">
                            <form action="{{ route('portal.app-updates.tester', $c) }}" method="post" style="margin:0;">
                                @csrf
                                <button type="submit" class="btn btn--secondary btn--tiny">{{ $c->update_tester ? 'Remove' : 'Make test client' }}</button>
                            </form>
                        </td>
                    </tr>
                @empty
                    <tr><td colspan="6" style="text-align:center;padding:2rem;color:var(--text-secondary);">No customers yet.</td></tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

<div class="card card--flush">
    <div class="table-wrap">
        <table class="data-table">
            <thead><tr><th>App version on phones</th><th>Phones</th></tr></thead>
            <tbody>
                @forelse($byVersion as $code => $v)
                    <tr><td>{{ $v['name'] ?: '—' }} <span class="cell-sub">({{ $code }})</span></td><td>{{ $v['count'] }}</td></tr>
                @empty
                    <tr><td colspan="2" style="text-align:center;padding:2rem;color:var(--text-secondary);">No phone has reported its version yet.</td></tr>
                @endforelse
            </tbody>
        </table>
    </div>
</div>

@endsection
