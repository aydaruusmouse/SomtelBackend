<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\AppAccount;
use App\Models\AppUsageMonthly;
use App\Models\License;
use App\Models\LicenseActivation;
use App\Services\LicenseJwtService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\DB;

class UsageController extends Controller
{
    public function __construct(
        private LicenseJwtService $jwt,
    ) {}

    public function sync(Request $request): JsonResponse
    {
        $data = $request->validate([
            'device_id' => ['required', 'string', 'max:128'],
            // Optional: app builds before 1.3.5 do not send it.
            'app_version' => ['nullable', 'string', 'max:32'],
            'app_version_code' => ['nullable', 'integer', 'min:0'],
            'months' => ['required', 'array', 'min:1', 'max:24'],
            'months.*.period' => ['required', 'string', 'regex:/^\d{4}-\d{2}$/'],
            'months.*.days_active' => ['required', 'integer', 'min:0', 'max:31'],
            'months.*.transfer_count' => ['required', 'integer', 'min:0'],
            'months.*.transfer_sum' => ['required', 'numeric', 'min:0'],
        ]);

        $claims = $this->decodeBearer($request);
        if ($claims === null) {
            return response()->json(['message' => 'Missing or invalid bearer token'], 401);
        }

        $deviceId = trim($data['device_id']);
        if (($claims->did ?? '') !== $deviceId) {
            return response()->json(['message' => 'Device mismatch'], 403);
        }

        $accountId = (int) ($claims->aid ?? 0);
        if ($accountId <= 0) {
            return response()->json(['message' => 'Account-bound license required'], 403);
        }

        /** @var AppAccount|null $account */
        $account = AppAccount::query()->find($accountId);
        if ($account === null) {
            return response()->json(['message' => 'Account not found'], 404);
        }

        $licenseId = (int) ($claims->lid ?? $claims->sub ?? 0);
        /** @var License|null $license */
        $license = License::query()->find($licenseId);
        if ($license === null || (int) $license->app_account_id !== $accountId) {
            return response()->json(['message' => 'License not found for account'], 404);
        }

        $activation = LicenseActivation::query()
            ->where('license_id', $license->id)
            ->where('device_id', $deviceId)
            ->first();
        if ($activation === null) {
            return response()->json(['message' => 'Not activated on this device'], 403);
        }

        $now = now();

        if (! empty($data['app_version'])) {
            $activation->forceFill([
                'app_version' => $data['app_version'],
                'app_version_code' => $data['app_version_code'] ?? null,
                'app_version_reported_at' => $now,
            ])->save();
        }

        DB::transaction(function () use ($accountId, $deviceId, $data, $now): void {
            foreach ($data['months'] as $row) {
                AppUsageMonthly::query()->updateOrCreate(
                    [
                        'app_account_id' => $accountId,
                        'device_id' => $deviceId,
                        'period' => $row['period'],
                    ],
                    [
                        'days_active' => (int) $row['days_active'],
                        'transfer_count' => (int) $row['transfer_count'],
                        'transfer_sum' => $row['transfer_sum'],
                        'last_synced_at' => $now,
                    ],
                );
            }
        });

        return response()->json([
            'ok' => true,
            'synced' => count($data['months']),
        ]);
    }

    private function decodeBearer(Request $request): ?object
    {
        $header = $request->header('Authorization', '');
        if (! is_string($header) || ! str_starts_with($header, 'Bearer ')) {
            return null;
        }
        $raw = trim(substr($header, 7));
        if ($raw === '') {
            return null;
        }

        try {
            return $this->jwt->decode($raw);
        } catch (\InvalidArgumentException) {
            return null;
        }
    }
}
