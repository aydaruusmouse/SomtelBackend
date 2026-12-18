<?php

namespace App\Http\Controllers\Portal;

use App\Support\ListFilter;
use App\Http\Controllers\Controller;
use App\Models\BillingSetting;
use App\Models\LicensePayment;
use App\Models\LicensePlan;
use App\Models\PaymentChannel;
use Illuminate\Http\RedirectResponse;
use Illuminate\Http\Request;
use Illuminate\View\View;

/** Payments customers submitted from the app (approve to extend the license), plans and channels. */
class BillingController extends Controller
{
    public function index(Request $request): View
    {
        $status = (string) $request->query('status', LicensePayment::PENDING);
        $payments = ListFilter::from($request)->apply(LicensePayment::query(), ['reference', 'payer_phone', 'plan_name', 'channel_name', 'appAccount.username', 'appAccount.phone', 'appAccount.exchange_number'])
            ->with(['license.appAccount', 'recordedBy'])
            ->when($status !== 'all', fn ($q) => $q->where('status', $status))
            ->latest()
            ->paginate(30)
            ->withQueryString();

        return view('portal.billing.index', [
            'status' => $status,
            'payments' => $payments,
            'pendingCount' => LicensePayment::query()->where('status', LicensePayment::PENDING)->count(),
            'plans' => LicensePlan::query()->orderBy('sort')->orderBy('days')->get(),
            'allAccounts' => \App\Models\AppAccount::query()->orderBy('username')->get(['id', 'username', 'phone', 'exchange_number']),
            'channels' => PaymentChannel::query()->orderBy('sort')->orderBy('id')->get(),
            'settings' => $settings = BillingSetting::current(),
            'approvedMonth' => LicensePayment::query()->where('status', LicensePayment::APPROVED)
                ->where('decided_at', '>=', now()->startOfMonth())->get(['amount', 'currency']),
            'expiring' => \App\Models\License::query()->with('appAccount')
                ->whereNotNull('expires_at')
                ->whereBetween('expires_at', [now()->subDays($settings->grace_days), now()->addDays(max(7, $settings->reminder_days_before))])
                ->orderBy('expires_at')->limit(12)->get(),
        ]);
    }

    /** Admin records a payment taken by hand (cash, ZAAD…); optional discount, partial amounts allowed. */
    public function record(Request $request): RedirectResponse
    {
        $data = $request->validate([
            'app_account_id' => ['required', 'integer', 'exists:app_accounts,id'],
            'license_plan_id' => ['nullable', 'integer', 'exists:license_plans,id'],
            'days' => ['required', 'integer', 'min:1', 'max:3650'],
            'list_price' => ['required', 'numeric', 'min:0', 'max:100000'],
            'discount' => ['nullable', 'numeric', 'min:0', 'lte:list_price'],
            'amount' => ['required', 'numeric', 'min:0', 'max:100000'],
            'currency' => ['required', 'in:USD,SLSH'],
            'method' => ['required', 'in:'.implode(',', LicensePayment::METHODS)],
            'reference' => ['nullable', 'string', 'max:120'],
            'paid_at' => ['required', 'date', 'before_or_equal:tomorrow'],
            'extend' => ['nullable', 'boolean'],
            'note' => ['nullable', 'string', 'max:255'],
        ]);

        $account = \App\Models\AppAccount::query()->findOrFail($data['app_account_id']);
        $license = $account->primaryLicense();
        if ($license === null) {
            return back()->withErrors(['app_account_id' => 'This customer has no license yet.'])->withInput();
        }
        $plan = isset($data['license_plan_id']) ? LicensePlan::query()->find($data['license_plan_id']) : null;
        $extend = $request->boolean('extend');

        $payment = LicensePayment::recordManual([
            'license_id' => $license->id,
            'app_account_id' => $account->id,
            'license_plan_id' => $plan?->id,
            'plan_name' => $plan?->name ?? ($data['days'].' days'),
            'days' => (int) $data['days'],
            'list_price' => (float) $data['list_price'],
            'discount' => (float) ($data['discount'] ?? 0),
            'amount' => (float) $data['amount'],
            'currency' => $data['currency'],
            'method' => $data['method'],
            'reference' => $data['reference'] ?? null,
            'paid_at' => \Illuminate\Support\Carbon::parse($data['paid_at']),
            'note' => $data['note'] ?? null,
        ], $extend, $request->user()?->id);

        $msg = 'Payment recorded for '.($account->username ?: $account->phone).'.';
        if ($payment->isPartial()) {
            $msg .= ' Partial: $'.number_format($payment->balanceDue(), 2).' still due.';
        }
        $msg .= $extend ? ' License extended to '.$payment->extended_to?->format('Y-m-d').'.' : ' License not extended.';

        return back()->with('status', $msg);
    }

    public function approve(Request $request, LicensePayment $payment): RedirectResponse
    {
        if ($payment->status !== LicensePayment::PENDING) {
            return back()->with('status', 'This payment was already decided.');
        }
        $payment->approve($request->string('note')->trim()->toString() ?: null);

        return back()->with('status', 'Approved. License extended to '.$payment->fresh()->extended_to?->format('Y-m-d').'.');
    }

    public function reject(Request $request, LicensePayment $payment): RedirectResponse
    {
        $payment->reject($request->string('note')->trim()->toString() ?: null);

        return back()->with('status', 'Payment rejected.');
    }

    public function savePlan(Request $request): RedirectResponse
    {
        $data = $request->validate([
            'id' => ['nullable', 'integer'],
            'name' => ['required', 'string', 'max:80'],
            'days' => ['required', 'integer', 'min:1', 'max:3650'],
            'price' => ['required', 'numeric', 'min:0'],
            'currency' => ['required', 'string', 'max:8'],
            'sort' => ['nullable', 'integer'],
        ]);
        $data['is_active'] = $request->boolean('is_active');
        $data['sort'] = (int) ($data['sort'] ?? 0);
        LicensePlan::query()->updateOrCreate(['id' => $data['id'] ?? null], collect($data)->except('id')->all());

        return back()->with('status', 'Plan saved.');
    }

    public function saveSettings(Request $request): RedirectResponse
    {
        $data = $request->validate([
            'slsh_rate' => ['required', 'numeric', 'min:1'],
            'grace_days' => ['required', 'integer', 'min:0', 'max:60'],
            'reminder_days_before' => ['required', 'integer', 'min:0', 'max:60'],
            'reminder_time' => ['required', 'date_format:H:i'],
            'support_phone' => ['nullable', 'string', 'max:32'],
        ]);
        BillingSetting::current()->update($data);

        return back()->with('status', 'Renewal settings saved. Phones pick up the grace days at their next license refresh.');
    }

    public function deletePlan(LicensePlan $plan): RedirectResponse
    {
        LicensePayment::query()->where('license_plan_id', $plan->id)->exists()
            ? $plan->update(['is_active' => false])
            : $plan->delete();

        return back()->with('status', 'Plan removed.');
    }

    public function saveChannel(Request $request): RedirectResponse
    {
        $data = $request->validate([
            'id' => ['nullable', 'integer'],
            'name' => ['required', 'string', 'max:80'],
            'company' => ['nullable', 'string', 'max:40'],
            'account_number' => ['required', 'string', 'max:60'],
            'account_name' => ['nullable', 'string', 'max:120'],
            'pay_code' => ['nullable', 'string', 'max:120'],
            'pay_currency' => ['required', 'in:USD,SLSH'],
            'instructions' => ['nullable', 'string', 'max:1000'],
            'sort' => ['nullable', 'integer'],
        ]);
        $data['is_active'] = $request->boolean('is_active');
        $data['sort'] = (int) ($data['sort'] ?? 0);
        PaymentChannel::query()->updateOrCreate(['id' => $data['id'] ?? null], collect($data)->except('id')->all());

        return back()->with('status', 'Payment channel saved.');
    }

    public function deleteChannel(PaymentChannel $channel): RedirectResponse
    {
        LicensePayment::query()->where('payment_channel_id', $channel->id)->exists()
            ? $channel->update(['is_active' => false])
            : $channel->delete();

        return back()->with('status', 'Payment channel removed.');
    }
}
