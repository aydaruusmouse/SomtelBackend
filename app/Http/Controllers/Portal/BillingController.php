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
            ->with(['license.appAccount'])
            ->when($status !== 'all', fn ($q) => $q->where('status', $status))
            ->latest()
            ->paginate(30)
            ->withQueryString();

        return view('portal.billing.index', [
            'status' => $status,
            'payments' => $payments,
            'pendingCount' => LicensePayment::query()->where('status', LicensePayment::PENDING)->count(),
            'plans' => LicensePlan::query()->orderBy('sort')->orderBy('days')->get(),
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
