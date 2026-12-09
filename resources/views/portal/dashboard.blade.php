@extends('portal.layout')

@section('title', 'Dashboard')

@section('content')
<div class="page-header" style="display:flex;flex-wrap:wrap;align-items:flex-end;justify-content:space-between;gap:1rem;">
    <div>
        <h1>Dashboard</h1>
        <p>License health, sales mix, and synced transfer activity — use this to renew, follow up, and plan.</p>
    </div>
    <div class="btn-row" style="margin:0;">
        <a href="{{ route('portal.customers.index', ['new' => 1]) }}" class="btn btn--primary">+ New customer</a>
        <a href="{{ route('portal.agents.index', ['new' => 1]) }}" class="btn btn--secondary">+ New agent</a>
    </div>
</div>

<div class="stat-grid">
    <div class="stat-card">
        <div class="stat-value">{{ $customerCount }}</div>
        <div class="stat-label">Customers</div>
        <div class="stat-delta {{ $customerGrowth >= 0 ? 'up' : 'down' }}">
            {{ $customerGrowth >= 0 ? '+' : '' }}{{ $customerGrowth }} this month
            <span style="font-weight:500;color:var(--text-secondary);">({{ $newLastMonth }} last month)</span>
        </div>
    </div>
    <div class="stat-card stat-card--ok">
        <div class="stat-value">{{ $activeLicenses }}</div>
        <div class="stat-label">Active licenses</div>
        <div class="stat-delta">{{ $licenseCount }} total · {{ $revokedLicenses }} revoked</div>
    </div>
    <div class="stat-card stat-card--warn">
        <div class="stat-value">{{ $expiringSoon }}</div>
        <div class="stat-label">Expiring in 7 days</div>
        <div class="stat-delta">Renew now so they are not locked out</div>
    </div>
    <div class="stat-card {{ $expiredLicenses > 0 ? 'stat-card--danger' : '' }}">
        <div class="stat-value">{{ $expiredLicenses }}</div>
        <div class="stat-label">Expired (need action)</div>
        <div class="stat-delta">{{ $neverActivated }} never signed in</div>
    </div>
    <div class="stat-card">
        <div class="stat-value">{{ number_format($transfersThisMonth) }}</div>
        <div class="stat-label">Transfers · {{ $thisPeriod }}</div>
        <div class="stat-delta">From app usage sync</div>
    </div>
    <div class="stat-card">
        <div class="stat-value">${{ number_format($volumeThisMonth, 2) }}</div>
        <div class="stat-label">Transfer volume · {{ $thisPeriod }}</div>
        <div class="stat-delta">{{ $agentCount }} active agents</div>
    </div>
    <div class="stat-card">
        <div class="stat-value">{{ $agentCustomers }}</div>
        <div class="stat-label">Agent-marked customers</div>
        <div class="stat-delta">{{ $directCustomers }} direct / admin sales</div>
    </div>
    <div class="stat-card">
        @php
            $viaAgents = $customerCount > 0 ? round(100 * $agentCustomers / $customerCount) : 0;
        @endphp
        <div class="stat-value">{{ $viaAgents }}%</div>
        <div class="stat-label">Sales via agents</div>
        <div class="stat-delta">Rest are admin / direct</div>
    </div>
</div>

<div class="chart-grid">
    <div class="card card--flush">
        <div style="padding:1.15rem 1.25rem 0.5rem;">
            <h2 style="margin:0;font-size:1.05rem;font-weight:700;">Renew in the next 14 days</h2>
            <p class="hint" style="margin:0.35rem 0 0;">Open the customer and extend expiry before they are locked out.</p>
        </div>
        <div class="table-wrap">
            <table class="data-table">
                <thead>
                    <tr>
                        <th>Customer</th>
                        <th>Remaining</th>
                        <th>Expires</th>
                        <th></th>
                    </tr>
                </thead>
                <tbody>
                    @forelse($expiringList as $license)
                        <tr>
                            <td>
                                {{ $license->appAccount?->username ?: $license->appAccount?->phone ?: '—' }}
                                @if($license->appAccount?->exchange_number)
                                    <div class="hint" style="margin:0;">{{ $license->appAccount->exchange_number }}</div>
                                @endif
                            </td>
                            <td>{{ $license->remainingDaysLabel() }}</td>
                            <td class="cell-mono">{{ $license->expires_at?->format('Y-m-d') }}</td>
                            <td>
                                @if($license->appAccount)
                                    <a href="{{ route('portal.customers.show', $license->appAccount) }}" class="link-arrow">Open →</a>
                                @endif
                            </td>
                        </tr>
                    @empty
                        <tr>
                            <td colspan="4" style="text-align:center;padding:1.75rem;color:var(--text-secondary);">No licenses expire in the next 14 days.</td>
                        </tr>
                    @endforelse
                </tbody>
            </table>
        </div>
    </div>
    <div class="card card--flush">
        <div style="padding:1.15rem 1.25rem 0.5rem;">
            <h2 style="margin:0;font-size:1.05rem;font-weight:700;">Top agents</h2>
            <p class="hint" style="margin:0.35rem 0 0;">Who is marking the most app sales.</p>
        </div>
        <div class="table-wrap">
            <table class="data-table">
                <thead>
                    <tr>
                        <th>Agent</th>
                        <th>Code</th>
                        <th>Customers</th>
                        <th></th>
                    </tr>
                </thead>
                <tbody>
                    @forelse($topAgents as $agent)
                        <tr>
                            <td>{{ $agent->name }}</td>
                            <td><span class="cell-mono">{{ $agent->code }}</span></td>
                            <td><span class="badge badge--muted">{{ $agent->customers_count }}</span></td>
                            <td><a href="{{ route('portal.agents.show', $agent) }}" class="link-arrow">Open →</a></td>
                        </tr>
                    @empty
                        <tr>
                            <td colspan="4" style="text-align:center;padding:1.75rem;color:var(--text-secondary);">No agents yet.</td>
                        </tr>
                    @endforelse
                </tbody>
            </table>
        </div>
    </div>
</div>

<div class="chart-grid">
    <div class="card chart-card">
        <h2>New customers (6 months)</h2>
        <p class="hint">Are we adding accounts, or is growth flat?</p>
        <canvas id="chartCustomers" height="220"></canvas>
    </div>
    <div class="card chart-card">
        <h2>Synced transfers (6 months)</h2>
        <p class="hint">Count and dollar volume from phones that synced online.</p>
        <canvas id="chartTransfers" height="220"></canvas>
    </div>
    <div class="card chart-card">
        <h2>License health</h2>
        <p class="hint">Expired and “expiring” are the renew queue.</p>
        <canvas id="chartHealth" height="220"></canvas>
    </div>
    <div class="card chart-card">
        <h2>Channel mix</h2>
        <p class="hint">Direct vs agent-marked customers.</p>
        <canvas id="chartChannel" height="220"></canvas>
    </div>
</div>

<script src="https://cdn.jsdelivr.net/npm/chart.js@4.4.7/dist/chart.umd.min.js"></script>
<script>
(function () {
    if (typeof Chart === 'undefined') return;
    if (window.__sugeDashCharts) {
        window.__sugeDashCharts.forEach(function (c) { try { c.destroy(); } catch (e) {} });
    }
    window.__sugeDashCharts = [];

    var labels = @json($chartLabels);
    var customers = @json($chartCustomers);
    var xferCount = @json($chartTransferCounts);
    var xferSum = @json($chartTransferSums);
    var health = @json($chartLicenseHealth);
    var direct = {{ (int) $directCustomers }};
    var viaAgent = {{ (int) $agentCustomers }};

    var tick = { color: '#5C6770', font: { size: 11 } };
    var grid = { color: 'rgba(213,222,230,.7)' };

    function el(id) { return document.getElementById(id); }

    if (el('chartCustomers')) {
        window.__sugeDashCharts.push(new Chart(el('chartCustomers'), {
            type: 'line',
            data: {
                labels: labels,
                datasets: [{
                    label: 'New customers',
                    data: customers,
                    borderColor: '#00B7D4',
                    backgroundColor: 'rgba(26,201,230,.18)',
                    fill: true,
                    tension: 0.35,
                    pointRadius: 4,
                    pointBackgroundColor: '#00B7D4'
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                plugins: { legend: { display: false } },
                scales: {
                    x: { ticks: tick, grid: { display: false } },
                    y: { beginAtZero: true, ticks: tick, grid: grid, precision: 0 }
                }
            }
        }));
    }

    if (el('chartTransfers')) {
        window.__sugeDashCharts.push(new Chart(el('chartTransfers'), {
            type: 'bar',
            data: {
                labels: labels,
                datasets: [
                    {
                        label: 'Transfers',
                        data: xferCount,
                        backgroundColor: '#7C6CFF',
                        borderRadius: 6,
                        yAxisID: 'y'
                    },
                    {
                        label: 'Volume $',
                        data: xferSum,
                        type: 'line',
                        borderColor: '#FF8E53',
                        backgroundColor: 'rgba(255,142,83,.15)',
                        tension: 0.35,
                        yAxisID: 'y1'
                    }
                ]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                plugins: { legend: { position: 'bottom', labels: { boxWidth: 10, font: { size: 11 } } } },
                scales: {
                    x: { ticks: tick, grid: { display: false } },
                    y: { beginAtZero: true, ticks: tick, grid: grid, position: 'left' },
                    y1: { beginAtZero: true, ticks: tick, grid: { display: false }, position: 'right' }
                }
            }
        }));
    }

    if (el('chartHealth')) {
        window.__sugeDashCharts.push(new Chart(el('chartHealth'), {
            type: 'doughnut',
            data: {
                labels: ['Active', 'Expiring 7d', 'Expired', 'Revoked'],
                datasets: [{
                    data: [health.active, health.expiring, health.expired, health.revoked],
                    backgroundColor: ['#10b981', '#f59e0b', '#ef4444', '#94a3b8'],
                    borderWidth: 0
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                plugins: { legend: { position: 'bottom', labels: { boxWidth: 10, font: { size: 11 } } } },
                cutout: '62%'
            }
        }));
    }

    if (el('chartChannel')) {
        window.__sugeDashCharts.push(new Chart(el('chartChannel'), {
            type: 'doughnut',
            data: {
                labels: ['Direct / admin', 'Agent-marked'],
                datasets: [{
                    data: [direct, viaAgent],
                    backgroundColor: ['#00B7D4', '#7C6CFF'],
                    borderWidth: 0
                }]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                plugins: { legend: { position: 'bottom', labels: { boxWidth: 10, font: { size: 11 } } } },
                cutout: '62%'
            }
        }));
    }
})();
</script>
@endsection
