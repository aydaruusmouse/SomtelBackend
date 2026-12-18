<?php

namespace App\Http\Controllers\Portal;

use App\Support\ListFilter;
use App\Http\Controllers\Controller;
use App\Models\Agent;
use App\Models\AppAccount;
use App\Models\License;
use App\Services\AppCustomerProvisioner;
use Illuminate\Http\RedirectResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\ValidationException;
use Illuminate\View\View;

class CustomerController extends Controller
{
    public function index(Request $request): View
    {
        $accounts = ListFilter::from($request)->apply(AppAccount::query(), ['username', 'name', 'phone', 'exchange_number', 'agent.name', 'agent.code'])
            ->with([
                'agent',
                'licenses' => fn ($q) => $q->orderByDesc('id'),
                'payments',
            ])
            ->when($request->query('pay'), fn ($q, $pay) => self::filterByPayment($q, (string) $pay))
            ->orderByDesc('id')
            ->simplePaginate(20)
            ->withQueryString();

        $agents = Agent::query()
            ->orderBy('name')
            ->get(['id', 'name', 'code', 'is_active']);

        $billing = \App\Models\BillingSetting::current();
        $plans = \App\Models\LicensePlan::query()->orderBy('sort')->orderBy('days')->get();
        $allAccounts = AppAccount::query()->orderBy('username')->get(['id', 'username', 'phone', 'exchange_number']);

        return view('portal.customers.index', compact('accounts', 'agents', 'billing', 'plans', 'allAccounts'));
    }

    /** ?pay=paid|due_soon|due|partial|pending|never — matches the Payment badge. */
    private static function filterByPayment($q, string $pay)
    {
        $reminder = max(1, (int) \App\Models\BillingSetting::current()->reminder_days_before);
        $latestLicense = fn ($cb) => $q->whereHas('licenses', function ($l) use ($cb) {
            $l->whereRaw('licenses.id = (select max(l2.id) from licenses l2 where l2.app_account_id = licenses.app_account_id)');
            $cb($l);
        });
        $pending = fn ($p) => $p->where('status', \App\Models\LicensePayment::PENDING);
        $partial = fn ($p) => $p->where('status', \App\Models\LicensePayment::APPROVED)
            ->whereNotNull('list_price')->whereRaw('list_price - discount - amount > 0.004');

        return match ($pay) {
            'pending' => $q->whereHas('payments', $pending),
            'partial' => $q->whereHas('payments', $partial)->whereDoesntHave('payments', $pending),
            'due' => $latestLicense(fn ($l) => $l->where('expires_at', '<', now())),
            'due_soon' => $latestLicense(fn ($l) => $l->whereBetween('expires_at', [now(), now()->addDays($reminder)])),
            'paid' => $latestLicense(fn ($l) => $l->where('expires_at', '>', now()->addDays($reminder)))
                ->whereHas('payments', fn ($p) => $p->where('status', \App\Models\LicensePayment::APPROVED)),
            'never' => $q->whereDoesntHave('payments', fn ($p) => $p->where('status', \App\Models\LicensePayment::APPROVED)),
            default => $q,
        };
    }

    public function create(): RedirectResponse
    {
        return redirect()->route('portal.customers.index', ['new' => 1]);
    }

    public function store(Request $request, AppCustomerProvisioner $provisioner): RedirectResponse
    {
        $data = $request->validate([
            'phone' => ['required', 'string', 'max:32'],
            'username' => ['required', 'string', 'min:3', 'max:64', 'unique:app_accounts,username'],
            'exchange_number' => ['required', 'string', 'min:2', 'max:64', 'unique:app_accounts,exchange_number'],
            'password' => ['required', 'string', 'min:6', 'max:255'],
            'label' => ['nullable', 'string', 'max:255'],
            'max_activations' => ['required', 'integer', 'min:1', 'max:99'],
            'expires_at' => ['nullable', 'date'],
            'agent_id' => ['nullable', 'integer', 'exists:agents,id'],
        ]);

        try {
            $result = $provisioner->create(
                $data['phone'],
                $data['password'],
                $data['label'] ?? null,
                (int) $data['max_activations'],
                isset($data['expires_at']) ? new \DateTimeImmutable($data['expires_at']) : null,
                ! empty($data['agent_id']) ? (int) $data['agent_id'] : null,
                $data['username'],
                $data['exchange_number'],
            );
        } catch (\Throwable $e) {
            return redirect()
                ->route('portal.customers.index', ['new' => 1])
                ->withInput()
                ->withErrors(['phone' => $e->getMessage()]);
        }

        return redirect()
            ->route('portal.customers.show', $result['account'])
            ->with('plain_license_key', $result['plain_license_key'])
            ->with('plain_password', $data['password']);
    }

    public function show(AppAccount $customer): View
    {
        $customer->load([
            'agent',
            'licenses' => fn ($q) => $q->withCount('activations')->with('activations')->orderByDesc('id'),
            'usageMonthly' => fn ($q) => $q->orderByDesc('period')->limit(48),
        ]);

        $usageSummaries = $customer->usageMonthly
            ->groupBy('period')
            ->map(function ($rows, string $period) {
                return (object) [
                    'period' => $period,
                    'days_active' => (int) $rows->max('days_active'),
                    'transfer_count' => (int) $rows->sum('transfer_count'),
                    'transfer_sum' => (float) $rows->sum('transfer_sum'),
                    'last_synced_at' => $rows->max('last_synced_at'),
                    'device_count' => $rows->count(),
                ];
            })
            ->sortByDesc('period')
            ->values();

        return view('portal.customers.show', [
            'customer' => $customer,
            'usageSummaries' => $usageSummaries,
            'agents' => Agent::query()->orderBy('name')->get(['id', 'name', 'code', 'is_active']),
        ]);
    }

    public function revokeLicense(License $license): RedirectResponse
    {
        $license->update(['revoked_at' => now()]);

        return back()->with('status', 'License revoked. The phone stops and signs out within a few minutes once it is online.');
    }

    /** New end date for a license that is still active — the phone picks it up without signing out. */
    public function extendLicense(Request $request, License $license): RedirectResponse
    {
        if (! $license->isUsable()) {
            return back()->with('status', 'This license is not active — use Reactivate instead.');
        }

        $data = $request->validate([
            'expires_at' => ['required', 'date'],
        ]);
        $end = self::portalTime($data['expires_at']);
        if ($end->isPast()) {
            return back()->withErrors(['expires_at' => 'Pick a time in the future.']);
        }
        $license->update(['expires_at' => $end]);

        return back()->with('status', 'Expiry changed to '.$end->copy()->timezone(config('licensing.portal_timezone'))->format('Y-m-d H:i:s').'. The phone shows it within a few minutes once it is online.');
    }

    public function activateLicense(Request $request, License $license): RedirectResponse
    {
        if ($license->isUsable()) {
            return back()->with('status', 'License is already active.');
        }

        $data = $request->validate([
            'expires_at' => ['nullable', 'date'],
        ]);

        $updates = ['revoked_at' => null];

        if ($license->isExpired() || isset($data['expires_at'])) {
            $updates['expires_at'] = isset($data['expires_at'])
                ? self::portalTime($data['expires_at'])
                : now()->addDays(30);
        }

        $license->update($updates);

        return back()->with('status', 'License reactivated. The customer can sign in again with the same license key.');
    }

    /** Trial or free days: works on active, expired and revoked licenses; the phone picks it up without signing out. */
    public function addDays(Request $request, License $license): RedirectResponse
    {
        $data = $request->validate(['days' => ['required', 'integer', 'min:1', 'max:3650']]);
        $license->addDays((int) $data['days']);

        return back()->with('status', 'Added '.$data['days'].' day(s). License now ends '.$license->expires_at->format('Y-m-d').'.');
    }

    /** Date/time typed on the portal (portal time zone) → UTC for storage. */
    private static function portalTime(string $value): \Illuminate\Support\Carbon
    {
        return \Illuminate\Support\Carbon::parse($value, config('licensing.portal_timezone'))->utc();
    }

    public function resetLicenseActivations(License $license): RedirectResponse
    {
        $deleted = $license->activations()->delete();

        return back()->with('status', "Cleared {$deleted} device activation(s). The customer can sign in again on a new or reinstalled phone.");
    }

    public function update(Request $request, AppAccount $customer): RedirectResponse
    {
        try {
            $data = $request->validate([
                'phone' => ['required', 'string', 'max:32'],
                'username' => ['required', 'string', 'min:3', 'max:64', 'unique:app_accounts,username,'.$customer->id],
                'exchange_number' => ['required', 'string', 'min:2', 'max:64', 'unique:app_accounts,exchange_number,'.$customer->id],
                'password' => ['nullable', 'string', 'min:6', 'max:255'],
                'agent_id' => ['nullable', 'integer', 'exists:agents,id'],
            ]);
        } catch (ValidationException $e) {
            return back()->withErrors($e->errors())->withInput()
                ->with('open_edit', 'customer')
                ->with('edit_customer_id', $customer->id);
        }

        $phone = AppAccount::normalizePhone($data['phone']);
        if (strlen($phone) < 8 || strlen($phone) > 15) {
            return back()->withInput()->with('open_edit', 'customer')->with('edit_customer_id', $customer->id)
                ->withErrors(['phone' => 'Phone must be 8–15 digits.']);
        }
        if (AppAccount::query()->where('phone', $phone)->where('id', '!=', $customer->id)->exists()) {
            return back()->withInput()->with('open_edit', 'customer')->with('edit_customer_id', $customer->id)
                ->withErrors(['phone' => 'An account with this phone already exists.']);
        }

        $updates = [
            'phone' => $phone,
            'username' => trim($data['username']),
            'exchange_number' => trim($data['exchange_number']),
            'name' => trim($data['username']),
        ];
        if ($request->has('agent_id')) {
            $updates['agent_id'] = ! empty($data['agent_id']) ? (int) $data['agent_id'] : null;
        }
        if (! empty($data['password'])) {
            $updates['password'] = $data['password'];
            // A password set on the portal is temporary: the user picks their own on next sign-in.
            $updates['must_change_password'] = true;
        }
        $customer->update($updates);

        return back()->with('status', 'Customer details updated.');
    }
}
