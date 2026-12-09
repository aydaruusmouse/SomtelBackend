<?php

namespace App\Services;

use App\Models\Agent;
use App\Models\AppAccount;
use App\Models\AppUsageMonthly;
use App\Models\License;
use App\Models\LicenseActivation;
use Illuminate\Support\Facades\DB;

class PortalDataPurgeService
{
    /**
     * Remove all app customers, licenses, usage sync rows, and agents.
     * Portal admin users are not affected.
     *
     * @return array{customers: int, agents: int, licenses: int, activations: int, usage_rows: int}
     */
    public function purgeCustomersAndAgents(): array
    {
        return DB::transaction(function (): array {
            $activations = LicenseActivation::query()->count();
            $licenses = License::query()->count();
            $usageRows = AppUsageMonthly::query()->count();
            $customers = AppAccount::query()->count();
            $agents = Agent::query()->count();

            LicenseActivation::query()->delete();
            License::query()->delete();
            AppUsageMonthly::query()->delete();
            AppAccount::query()->delete();
            Agent::query()->delete();

            return [
                'customers' => $customers,
                'agents' => $agents,
                'licenses' => $licenses,
                'activations' => $activations,
                'usage_rows' => $usageRows,
            ];
        });
    }
}
