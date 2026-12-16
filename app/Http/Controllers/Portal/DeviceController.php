<?php

namespace App\Http\Controllers\Portal;

use App\Support\ListFilter;
use App\Http\Controllers\Controller;
use App\Models\DeviceEvent;
use App\Models\DeviceLog;
use App\Models\DeviceStatus;
use Illuminate\Http\Request;
use Illuminate\View\View;

class DeviceController extends Controller
{
    private const FILTERS = ['all', 'online', 'problem', 'offline', 'stopped', 'outdated'];

    public function index(Request $request): View
    {
        $filter = in_array($request->query('filter'), self::FILTERS, true) ? $request->query('filter') : 'all';

        $lf = ListFilter::from($request);
        $devices = $lf->filterCollection(
            DeviceStatus::query()->with('appAccount')->orderByDesc('last_seen_at')->get(),
            fn (DeviceStatus $d) => implode(' ', [$d->appAccount?->username, $d->appAccount?->name, $d->appAccount?->phone, $d->appAccount?->exchange_number, $d->device_id, $d->app_version, $d->last_error, $d->device_maker, $d->device_model, $d->device_name]),
            fn (DeviceStatus $d) => $d->last_seen_at,
        );

        $latestVersionCode = (int) $devices->max('app_version_code');

        $counts = ['all' => $devices->count(), 'outdated' => 0];
        foreach (['online', 'problem', 'offline', 'stopped'] as $state) {
            $counts[$state] = 0;
        }
        foreach ($devices as $device) {
            $counts[$device->state()]++;
            if ($device->app_version_code !== null && $device->app_version_code < $latestVersionCode) {
                $counts['outdated']++;
            }
        }

        $shown = match ($filter) {
            'all' => $devices,
            'outdated' => $devices->filter(
                fn (DeviceStatus $d) => $d->app_version_code !== null && $d->app_version_code < $latestVersionCode
            ),
            default => $devices->filter(fn (DeviceStatus $d) => $d->state() === $filter),
        };

        // Offline and problem phones first — those need attention.
        $order = ['offline' => 0, 'problem' => 1, 'online' => 2, 'stopped' => 3];
        $shown = $shown->sortBy(fn (DeviceStatus $d) => $order[$d->state()])->values();

        return view('portal.devices.index', [
            'devices' => $shown,
            'counts' => $counts,
            'filter' => $filter,
            'latestVersionCode' => $latestVersionCode,
        ]);
    }

    public function show(Request $request, DeviceStatus $device): View
    {
        $device->load('appAccount');
        $lf = ListFilter::from($request);
        // Only classified problems (app 1.13+); older raw lines are noise.
        $logBase = DeviceLog::query()
            ->where('app_account_id', $device->app_account_id)
            ->where('device_id', $device->device_id)
            ->whereIn('tag', array_keys(DeviceLog::TYPES))
            ->when($request->filled('type'), fn ($q) => $q->where('tag', $request->query('type')));
        $logCount = (clone $logBase)->where('logged_at', '>=', now()->subDay())->count();
        if ($request->query('view') === 'logs') {
            $typeCounts = (clone $logBase)->where('logged_at', '>=', now()->subDay())
                ->selectRaw('tag, count(*) as n')->groupBy('tag')->pluck('n', 'tag');
            $logs = $lf->apply($logBase, ['message', 'tag', 'level'], 'logged_at')
                ->orderByDesc('logged_at')->orderByDesc('id')
                ->paginate(200)->withQueryString();

            return view('portal.devices.show', [
                'device' => $device,
                'view' => 'logs',
                'logs' => $logs,
                'typeCounts' => $typeCounts,
                'logCount' => $logCount,
            ]);
        }
        $events = ListFilter::from($request)->apply(DeviceEvent::query(), ['type', 'status', 'message', 'amount'], 'occurred_at')
            ->where('app_account_id', $device->app_account_id)
            ->where('device_id', $device->device_id)
            ->orderByDesc('occurred_at')
            ->orderByDesc('id')
            ->paginate(100)
            ->withQueryString();

        return view('portal.devices.show', [
            'device' => $device,
            'view' => 'events',
            'events' => $events,
            'logCount' => $logCount,
        ]);
    }
}
