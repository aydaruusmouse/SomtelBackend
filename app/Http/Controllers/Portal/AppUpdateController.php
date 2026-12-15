<?php

namespace App\Http\Controllers\Portal;

use App\Support\ListFilter;
use App\Http\Controllers\Controller;
use App\Models\AppAccount;
use App\Models\AppReleaseRollout;
use App\Models\DeviceStatus;
use App\Services\AppReleaseService;
use Illuminate\Http\RedirectResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\Rule;
use Illuminate\View\View;

/** Portal → App updates: who gets the published Nasiye release, and the test clients. */
class AppUpdateController extends Controller
{
    public function index(Request $request, AppReleaseService $releases): View
    {
        $release = $releases->current();
        $versionCode = $release ? (int) $release['versionCode'] : null;

        $devices = DeviceStatus::query()->whereNotNull('app_version_code')
            ->get(['app_account_id', 'app_version', 'app_version_code']);
        $byVersion = $devices
            ->groupBy('app_version_code')
            ->map(fn ($group) => ['name' => $group->first()->app_version, 'count' => $group->count()])
            ->sortKeysDesc();

        $customers = AppAccount::query()
            ->orderByDesc('update_tester')
            ->orderBy('username')
            ->get(['id', 'username', 'phone', 'exchange_number', 'update_tester', 'created_at']);
        $customers = ListFilter::from($request)->filterCollection(
            $customers,
            fn (AppAccount $c) => implode(' ', [$c->username, $c->phone, $c->exchange_number]),
            fn (AppAccount $c) => $c->created_at,
        );
        // Highest app version each customer's phones report.
        $customerVersion = $devices->groupBy('app_account_id')
            ->map(fn ($g) => $g->sortByDesc('app_version_code')->first());

        // The release each customer's phone is offered now ("" = nothing newer).
        $offeredTo = $customers->mapWithKeys(fn (AppAccount $c) => [
            $c->id => (string) ($releases->manifestForPhones($c->id)['versionName'] ?? ''),
        ]);

        return view('portal.app-updates.index', [
            'offeredTo' => $offeredTo,
            'release' => $release,
            'mode' => $versionCode !== null ? $releases->modeFor($versionCode) : null,
            'rollout' => $versionCode !== null ? $releases->rolloutFor($versionCode)?->load('updatedBy') : null,
            'apkExists' => $release ? $releases->apkExists($release) : false,
            'onRelease' => $versionCode !== null ? $devices->where('app_version_code', '>=', $versionCode)->count() : 0,
            'total' => $devices->count(),
            'byVersion' => $byVersion,
            'customers' => $customers,
            'customerVersion' => $customerVersion,
            'testerCount' => $customers->where('update_tester', true)->count(),
            // Every published release with its mode: a paused release falls back to the next one down.
            'allReleases' => collect($releases->releases())->map(fn (array $r, int $code) => [
                'release' => $r,
                'mode' => $releases->modeFor($code),
                'rollout' => $releases->rolloutFor($code)?->load('updatedBy'),
                'apkExists' => $releases->apkExists($r),
            ]),
            'everyoneGets' => (string) ($releases->manifestForPhones(null)['versionName'] ?? ''),
        ]);
    }

    public function setMode(Request $request, AppReleaseService $releases): RedirectResponse
    {
        $data = $request->validate([
            'version_code' => ['required', 'integer'],
            'mode' => ['required', Rule::in(AppReleaseRollout::MODES)],
            'note' => ['nullable', 'string', 'max:255'],
        ]);
        $release = $releases->releases()[(int) $data['version_code']] ?? null;
        if (! $release) {
            return back()->with('status', 'That release is not published — reload the page.');
        }
        AppReleaseRollout::query()->updateOrCreate(
            ['version_code' => (int) $data['version_code']],
            [
                'version_name' => $release['versionName'] ?? null,
                'mode' => $data['mode'],
                'note' => $data['note'] ?? null,
                'updated_by' => $request->user()?->id,
            ],
        );
        $name = $release['versionName'];
        $done = match ($data['mode']) {
            AppReleaseRollout::EVERYONE => "Nasiye {$name} is now offered to every phone.",
            AppReleaseRollout::TESTERS => "Nasiye {$name} is offered to test clients only.",
            default => "Nasiye {$name} is paused.",
        };
        // Say what regular clients get now — a paused release falls back to an older open one.
        $now = (string) ($releases->manifestForPhones(null)['versionName'] ?? '');

        return back()->with('status', $done.' '.($now !== ''
            ? "Clients who aren't test clients are offered {$now}."
            : "Clients who aren't test clients are offered no update."));
    }

    public function toggleTester(AppAccount $customer): RedirectResponse
    {
        $customer->update(['update_tester' => ! $customer->update_tester]);
        $who = $customer->username ?: $customer->phone;

        return back()->with('status', $customer->update_tester
            ? "{$who} is a test client — gets new releases first."
            : "{$who} is no longer a test client.");
    }
}
