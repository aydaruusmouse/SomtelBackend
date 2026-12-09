<?php

namespace App\Http\Controllers\Portal;

use App\Http\Controllers\Controller;
use App\Models\Agent;
use App\Models\AppAccount;
use App\Models\AppUsageMonthly;
use App\Models\License;
use Illuminate\View\View;

class DashboardController extends Controller
{
    public function __invoke(): View
    {
        $now = now();
        $in7 = $now->copy()->addDays(7);
        $thisMonthStart = $now->copy()->startOfMonth();
        $lastMonthStart = $now->copy()->subMonth()->startOfMonth();
        $thisPeriod = $now->format('Y-m');

        $activeLicenses = License::query()
            ->whereNull('revoked_at')
            ->where(fn ($q) => $q->whereNull('expires_at')->orWhere('expires_at', '>', $now))
            ->count();

        $expiredLicenses = License::query()
            ->whereNull('revoked_at')
            ->whereNotNull('expires_at')
            ->where('expires_at', '<=', $now)
            ->count();

        $expiringSoon = License::query()
            ->whereNull('revoked_at')
            ->whereNotNull('expires_at')
            ->whereBetween('expires_at', [$now, $in7])
            ->count();

        $revokedLicenses = License::query()->whereNotNull('revoked_at')->count();

        $neverActivated = License::query()
            ->whereNull('revoked_at')
            ->whereDoesntHave('activations')
            ->count();

        $newThisMonth = AppAccount::query()->where('created_at', '>=', $thisMonthStart)->count();
        $newLastMonth = AppAccount::query()
            ->where('created_at', '>=', $lastMonthStart)
            ->where('created_at', '<', $thisMonthStart)
            ->count();

        $directCustomers = AppAccount::query()->whereNull('agent_id')->count();
        $agentCustomers = AppAccount::query()->whereNotNull('agent_id')->count();

        $monthUsage = AppUsageMonthly::query()->where('period', $thisPeriod)->get();
        $transfersThisMonth = (int) $monthUsage->sum('transfer_count');
        $volumeThisMonth = (float) $monthUsage->sum('transfer_sum');

        $periods = [];
        for ($i = 5; $i >= 0; $i--) {
            $periods[] = $now->copy()->subMonths($i)->format('Y-m');
        }

        $customersByMonth = array_fill_keys($periods, 0);
        $from = $now->copy()->subMonths(5)->startOfMonth();
        AppAccount::query()
            ->where('created_at', '>=', $from)
            ->get(['created_at'])
            ->each(function (AppAccount $account) use (&$customersByMonth): void {
                $period = $account->created_at?->format('Y-m');
                if ($period !== null && array_key_exists($period, $customersByMonth)) {
                    $customersByMonth[$period]++;
                }
            });

        $usageByMonth = array_fill_keys($periods, ['count' => 0, 'sum' => 0.0]);
        AppUsageMonthly::query()
            ->whereIn('period', $periods)
            ->get(['period', 'transfer_count', 'transfer_sum'])
            ->each(function (AppUsageMonthly $row) use (&$usageByMonth): void {
                if (! isset($usageByMonth[$row->period])) {
                    return;
                }
                $usageByMonth[$row->period]['count'] += (int) $row->transfer_count;
                $usageByMonth[$row->period]['sum'] += (float) $row->transfer_sum;
            });

        $expiringList = License::query()
            ->with('appAccount')
            ->whereNull('revoked_at')
            ->whereNotNull('expires_at')
            ->whereBetween('expires_at', [$now, $now->copy()->addDays(14)])
            ->orderBy('expires_at')
            ->limit(8)
            ->get();

        $topAgents = Agent::query()
            ->withCount('customers')
            ->orderByDesc('customers_count')
            ->limit(6)
            ->get();

        $customerGrowth = $newThisMonth - $newLastMonth;

        return view('portal.dashboard', [
            'customerCount' => AppAccount::query()->count(),
            'licenseCount' => License::query()->count(),
            'activeLicenses' => $activeLicenses,
            'expiredLicenses' => $expiredLicenses,
            'expiringSoon' => $expiringSoon,
            'revokedLicenses' => $revokedLicenses,
            'neverActivated' => $neverActivated,
            'agentCount' => Agent::query()->where('is_active', true)->count(),
            'newThisMonth' => $newThisMonth,
            'newLastMonth' => $newLastMonth,
            'customerGrowth' => $customerGrowth,
            'directCustomers' => $directCustomers,
            'agentCustomers' => $agentCustomers,
            'transfersThisMonth' => $transfersThisMonth,
            'volumeThisMonth' => $volumeThisMonth,
            'thisPeriod' => $thisPeriod,
            'chartLabels' => $periods,
            'chartCustomers' => array_values($customersByMonth),
            'chartTransferCounts' => array_map(fn ($row) => $row['count'], array_values($usageByMonth)),
            'chartTransferSums' => array_map(fn ($row) => round($row['sum'], 2), array_values($usageByMonth)),
            'chartLicenseHealth' => [
                'active' => max(0, $activeLicenses - $expiringSoon),
                'expiring' => $expiringSoon,
                'expired' => $expiredLicenses,
                'revoked' => $revokedLicenses,
            ],
            'expiringList' => $expiringList,
            'topAgents' => $topAgents,
        ]);
    }
}
