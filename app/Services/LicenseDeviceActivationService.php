<?php

namespace App\Services;

use App\Models\AppUsageMonthly;
use App\Models\License;
use App\Models\LicenseActivation;
use Illuminate\Http\JsonResponse;
use Illuminate\Support\Facades\DB;

class LicenseDeviceActivationService
{
    public function __construct(
        private LicenseJwtService $jwt,
    ) {}

    public function activateAndIssueToken(
        License $license,
        string $deviceId,
        ?string $previousDeviceId = null,
        bool $allowExpiredLicense = false,
    ): string {
        return DB::transaction(function () use ($license, $deviceId, $previousDeviceId, $allowExpiredLicense) {
            $this->migrateLegacyDeviceId($license, $deviceId, $previousDeviceId);

            $existing = LicenseActivation::query()
                ->where('license_id', $license->id)
                ->where('device_id', $deviceId)
                ->lockForUpdate()
                ->first();

            if ($existing === null) {
                $count = LicenseActivation::query()
                    ->where('license_id', $license->id)
                    ->lockForUpdate()
                    ->count();
                if ($count >= $license->max_activations) {
                    throw new \RuntimeException('ACTIVATION_LIMIT');
                }
                LicenseActivation::query()->create([
                    'license_id' => $license->id,
                    'device_id' => $deviceId,
                    'activated_at' => now(),
                ]);
            } else {
                $existing->update(['last_refreshed_at' => now()]);
            }

            $license->loadMissing('appAccount');

            return $this->jwt->issue($license, $deviceId, $license->appAccount, $allowExpiredLicense);
        });
    }

    /**
     * When the app switches from a random install UUID to ANDROID_ID, retarget the
     * existing activation (and usage rows) so Max devices is not consumed twice.
     */
    private function migrateLegacyDeviceId(
        License $license,
        string $deviceId,
        ?string $previousDeviceId,
    ): void {
        $previous = trim((string) $previousDeviceId);
        if ($previous === '' || $previous === $deviceId) {
            return;
        }

        $alreadyNew = LicenseActivation::query()
            ->where('license_id', $license->id)
            ->where('device_id', $deviceId)
            ->lockForUpdate()
            ->first();
        if ($alreadyNew !== null) {
            return;
        }

        $old = LicenseActivation::query()
            ->where('license_id', $license->id)
            ->where('device_id', $previous)
            ->lockForUpdate()
            ->first();
        if ($old === null) {
            return;
        }

        $old->update(['device_id' => $deviceId]);

        $accountId = (int) ($license->app_account_id ?? 0);
        if ($accountId <= 0) {
            return;
        }

        $oldRows = AppUsageMonthly::query()
            ->where('app_account_id', $accountId)
            ->where('device_id', $previous)
            ->get();
        foreach ($oldRows as $row) {
            $clash = AppUsageMonthly::query()
                ->where('app_account_id', $accountId)
                ->where('device_id', $deviceId)
                ->where('period', $row->period)
                ->exists();
            if ($clash) {
                $row->delete();
                continue;
            }
            $row->update(['device_id' => $deviceId]);
        }
    }

    public function jsonActivationLimit(): JsonResponse
    {
        return response()->json(['message' => 'Activation limit reached'], 403);
    }
}
