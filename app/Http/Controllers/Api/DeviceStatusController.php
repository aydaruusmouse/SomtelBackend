<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Api\Concerns\DecodesLicenseBearer;
use App\Http\Controllers\Controller;
use App\Models\DeviceEvent;
use App\Models\DeviceLog;
use App\Models\DeviceStatus;
use App\Models\License;
use App\Models\LicenseActivation;
use App\Models\UssdFlow;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Support\Carbon;

/** Heartbeat from the app every few minutes while the monitor runs (portal "Devices" page). */
class DeviceStatusController extends Controller
{
    use DecodesLicenseBearer;

    public function heartbeat(Request $request): JsonResponse
    {
        $data = $request->validate([
            'device_id' => ['required', 'string', 'max:128'],
            'app_version' => ['nullable', 'string', 'max:32'],
            'app_version_code' => ['nullable', 'integer', 'min:0'],
            'monitor_running' => ['required', 'boolean'],
            'device_maker' => ['nullable', 'string', 'max:64'],
            'device_model' => ['nullable', 'string', 'max:64'],
            'device_name' => ['nullable', 'string', 'max:64'],
            'android_version' => ['nullable', 'string', 'max:16'],
            'mode' => ['nullable', 'string', 'in:sms,loop'],
            'accessibility_enabled' => ['nullable', 'boolean'],
            'ussd_busy' => ['nullable', 'boolean'],
            'battery_pct' => ['nullable', 'integer', 'min:0', 'max:100'],
            'charging' => ['nullable', 'boolean'],
            'last_balance' => ['nullable', 'numeric', 'min:0'],
            'last_balance_at_ms' => ['nullable', 'integer', 'min:0'],
            'last_transfer_amount' => ['nullable', 'numeric', 'min:0'],
            'last_transfer_at_ms' => ['nullable', 'integer', 'min:0'],
            'last_transfer_status' => ['nullable', 'string', 'in:sent,unconfirmed,failed'],
            'unconfirmed_count' => ['nullable', 'integer', 'min:0'],
            'today_deposits' => ['nullable', 'integer', 'min:0'],
            'today_sent' => ['nullable', 'integer', 'min:0'],
            'today_sent_sum' => ['nullable', 'numeric', 'min:0'],
            'today_failed' => ['nullable', 'integer', 'min:0'],
            'today_unconfirmed' => ['nullable', 'integer', 'min:0'],
            'last_error' => ['nullable', 'string', 'max:255'],
            'last_error_at_ms' => ['nullable', 'integer', 'min:0'],
            'events' => ['nullable', 'array', 'max:100'],
            'events.*.id' => ['required', 'string', 'max:64'],
            'events.*.type' => ['required', 'string', 'in:transfer,transfer_confirmed,error,monitor_start,monitor_stop'],
            'events.*.at_ms' => ['required', 'integer', 'min:0'],
            'events.*.amount' => ['nullable', 'numeric', 'min:0'],
            'events.*.status' => ['nullable', 'string', 'in:sent,unconfirmed,failed'],
            'events.*.message' => ['nullable', 'string', 'max:255'],
            'logs' => ['nullable', 'array', 'max:300'],
            'logs.*.at_ms' => ['required', 'integer', 'min:0'],
            'logs.*.level' => ['required', 'string', 'in:V,D,I,W,E,F'],
            'logs.*.tag' => ['nullable', 'string', 'max:32'],
            'logs.*.text' => ['required', 'string', 'max:500'],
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
        $licenseId = (int) ($claims->lid ?? $claims->sub ?? 0);
        /** @var License|null $license */
        $license = License::query()->find($licenseId);
        if ($accountId <= 0 || $license === null || (int) $license->app_account_id !== $accountId) {
            return response()->json(['message' => 'License not found for account'], 403);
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

        DeviceStatus::query()->updateOrCreate(
            ['app_account_id' => $accountId, 'device_id' => $deviceId],
            [
                'app_version' => $data['app_version'] ?? null,
                'app_version_code' => $data['app_version_code'] ?? null,
                'monitor_running' => (bool) $data['monitor_running'],
                // Older apps don't send the model: keep what an earlier report stored.
                ...array_filter([
                    'device_maker' => $data['device_maker'] ?? null,
                    'device_model' => $data['device_model'] ?? null,
                    'device_name' => $data['device_name'] ?? null,
                    'android_version' => $data['android_version'] ?? null,
                ], fn ($v) => $v !== null && $v !== ''),
                'mode' => $data['mode'] ?? null,
                'accessibility_enabled' => (bool) ($data['accessibility_enabled'] ?? false),
                'ussd_busy' => (bool) ($data['ussd_busy'] ?? false),
                'battery_pct' => $data['battery_pct'] ?? null,
                'charging' => $data['charging'] ?? null,
                'last_balance' => $data['last_balance'] ?? null,
                'last_balance_at' => $this->fromMs($data['last_balance_at_ms'] ?? null),
                'last_transfer_amount' => $data['last_transfer_amount'] ?? null,
                'last_transfer_at' => $this->fromMs($data['last_transfer_at_ms'] ?? null),
                'last_transfer_status' => $data['last_transfer_status'] ?? null,
                'unconfirmed_count' => (int) ($data['unconfirmed_count'] ?? 0),
                'today_deposits' => (int) ($data['today_deposits'] ?? 0),
                'today_sent' => (int) ($data['today_sent'] ?? 0),
                'today_sent_sum' => $data['today_sent_sum'] ?? 0,
                'today_failed' => (int) ($data['today_failed'] ?? 0),
                'today_unconfirmed' => (int) ($data['today_unconfirmed'] ?? 0),
                'last_error' => $data['last_error'] ?? null,
                'last_error_at' => $this->fromMs($data['last_error_at_ms'] ?? null),
                'last_seen_at' => $now,
                'last_ip' => $request->ip(),
            ],
        );

        $rows = array_map(fn (array $e) => [
            'app_account_id' => $accountId,
            'device_id' => $deviceId,
            'client_event_id' => $e['id'],
            'type' => $e['type'],
            'amount' => $e['amount'] ?? null,
            'status' => $e['status'] ?? null,
            'message' => $e['message'] ?? null,
            'occurred_at' => $this->fromMs($e['at_ms']) ?? $now,
            'received_at' => $now,
        ], $data['events'] ?? []);
        if ($rows !== []) {
            // Re-sent events (response lost on a bad connection) are skipped by the unique key.
            DeviceEvent::query()->insertOrIgnore($rows);
        }

        $logRows = array_map(fn (array $l) => [
            'app_account_id' => $accountId,
            'device_id' => $deviceId,
            'level' => $l['level'],
            'tag' => $l['tag'] ?? null,
            'message' => mb_substr($l['text'], 0, 500),
            'logged_at' => $this->fromMs($l['at_ms']) ?? $now,
            'received_at' => $now,
        ], $data['logs'] ?? []);
        if ($logRows !== []) {
            DeviceLog::query()->insert($logRows);
            if (random_int(1, 50) === 1) {
                DeviceLog::query()->where('logged_at', '<', now()->subDays(DeviceLog::KEEP_DAYS))->delete();
            }
        }

        // The phone re-downloads USSD flows only when this changes, and refreshes its license token
        // when the portal changed the license (new end date, revoked) — see LicenseController::refresh.
        return response()->json([
            'ok' => true,
            'events' => count($rows),
            'logs' => count($logRows),
            'flows_version' => UssdFlow::catalogVersion(),
            'license' => [
                'status' => $license->isRevoked() ? 'revoked' : ($license->isExpired() ? 'expired' : 'ok'),
                'expires_at' => $license->expires_at?->getTimestamp() ?? 0,
            ],
        ]);
    }

    /** Phone clock → server time; ignores values in the future (wrong phone clock). */
    private function fromMs(?int $ms): ?Carbon
    {
        if ($ms === null || $ms <= 0) {
            return null;
        }
        $at = Carbon::createFromTimestampMs($ms);

        return $at->gt(now()->addMinutes(5)) ? now() : $at;
    }
}
