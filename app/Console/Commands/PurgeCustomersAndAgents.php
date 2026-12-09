<?php

namespace App\Console\Commands;

use App\Services\PortalDataPurgeService;
use Illuminate\Console\Command;

class PurgeCustomersAndAgents extends Command
{
    protected $signature = 'portal:purge-customers-agents {--force : Skip confirmation prompt}';

    protected $description = 'Delete all app customers, licenses, usage data, and agents (portal admins are kept)';

    public function handle(PortalDataPurgeService $purge): int
    {
        if (! $this->option('force')) {
            if (! $this->confirm('This permanently deletes ALL customers, licenses, and agents. Continue?')) {
                $this->info('Cancelled.');

                return self::SUCCESS;
            }
        }

        $counts = $purge->purgeCustomersAndAgents();

        $this->info(sprintf('Removed %d customer(s).', $counts['customers']));
        $this->info(sprintf('Removed %d agent(s).', $counts['agents']));
        $this->info(sprintf('Removed %d license(s).', $counts['licenses']));
        $this->info(sprintf('Removed %d device activation(s).', $counts['activations']));
        $this->info(sprintf('Removed %d usage row(s).', $counts['usage_rows']));

        return self::SUCCESS;
    }
}
