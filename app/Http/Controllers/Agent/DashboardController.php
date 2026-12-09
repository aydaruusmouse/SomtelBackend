<?php

namespace App\Http\Controllers\Agent;

use App\Http\Controllers\Controller;
use App\Models\License;
use Illuminate\Support\Collection;
use Illuminate\Support\Facades\Auth;
use Illuminate\View\View;

class DashboardController extends Controller
{
    public function __invoke(): View
    {
        $agent = Auth::guard('agent')->user();
        $now = now();
        $in7 = $now->copy()->addDays(7);
        $in14 = $now->copy()->addDays(14);
        $thisMonthStart = $now->copy()->startOfMonth();
        $lastMonthStart = $now->copy()->subMonth()->startOfMonth();

        $customers = $agent->customers()
            ->with(['licenses' => fn ($q) => $q->withCount('activations')->orderByDesc('id')])
            ->orderByDesc('created_at')
            ->get();

        $active = 0;
        $expiring = 0;
        $expired = 0;
        $revoked = 0;
        $neverSignedIn = 0;

        foreach ($customers as $account) {
            $license = $account->primaryLicense();
            if ($license === null) {
                continue;
            }
            if ($license->isRevoked()) {
                $revoked++;

                continue;
            }
            if ($license->activations_count === 0) {
                $neverSignedIn++;
            }
            if ($license->isExpired()) {
                $expired++;
            } elseif ($license->expires_at !== null && $license->expires_at->lte($in7)) {
                $expiring++;
            } elseif ($license->isUsable()) {
                $active++;
            }
        }

        $newThisMonth = $customers->filter(
            fn ($c) => $c->created_at !== null && $c->created_at->gte($thisMonthStart)
        )->count();
        $newLastMonth = $customers->filter(function ($c) use ($lastMonthStart, $thisMonthStart) {
            if ($c->created_at === null) {
                return false;
            }

            return $c->created_at->gte($lastMonthStart) && $c->created_at->lt($thisMonthStart);
        })->count();
        $salesGrowth = $newThisMonth - $newLastMonth;

        $periods = [];
        for ($i = 5; $i >= 0; $i--) {
            $periods[] = $now->copy()->subMonths($i)->format('Y-m');
        }
        $chartLabels = array_map(
            fn (string $p) => \DateTimeImmutable::createFromFormat('Y-m', $p)?->format('M Y') ?? $p,
            $periods
        );
        $registrationsByMonth = array_fill_keys($periods, 0);
        $from = $now->copy()->subMonths(5)->startOfMonth();
        foreach ($customers as $account) {
            if ($account->created_at === null || $account->created_at->lt($from)) {
                continue;
            }
            $period = $account->created_at->format('Y-m');
            if (array_key_exists($period, $registrationsByMonth)) {
                $registrationsByMonth[$period]++;
            }
        }

        $followUpRows = $this->buildFollowUpRows($customers, $now, $in14);

        return view('agent.dashboard', [
            'agent' => $agent,
            'customerCount' => $customers->count(),
            'activeLicenses' => $active,
            'expiringSoon' => $expiring,
            'expiredLicenses' => $expired,
            'revokedLicenses' => $revoked,
            'neverSignedIn' => $neverSignedIn,
            'newThisMonth' => $newThisMonth,
            'newLastMonth' => $newLastMonth,
            'salesGrowth' => $salesGrowth,
            'chartLabels' => $chartLabels,
            'chartRegistrations' => array_values($registrationsByMonth),
            'recentCustomers' => $customers,
            'followUpRows' => $followUpRows,
            'licenseHealth' => [
                'active' => $active,
                'expiring' => $expiring,
                'expired' => $expired,
                'revoked' => $revoked,
            ],
        ]);
    }

    /**
     * @param  \Illuminate\Support\Collection<int, \App\Models\AppAccount>  $customers
     * @return \Illuminate\Support\Collection<int, array{account: \App\Models\AppAccount, license: License, reason: string}>
     */
    private function buildFollowUpRows(Collection $customers, \DateTimeInterface $now, \DateTimeInterface $in14): Collection
    {
        $rows = collect();

        foreach ($customers as $account) {
            $license = $account->primaryLicense();
            if ($license === null || $license->isRevoked()) {
                continue;
            }
            if ($license->isExpired()) {
                $rows->push([
                    'account' => $account,
                    'license' => $license,
                    'reason' => 'Expired — ask admin to renew',
                ]);

                continue;
            }
            if ($license->expires_at !== null && $license->expires_at->lte($in14)) {
                $rows->push([
                    'account' => $account,
                    'license' => $license,
                    'reason' => 'Expires '.$license->expires_at->format('M j').' — contact admin',
                ]);
            }
        }

        return $rows->sortBy(fn ($row) => $row['license']->expires_at ?? $now)->values();
    }
}
