<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\BillingSetting;
use App\Models\License;
use App\Models\LicensePayment;
use App\Models\LicensePlan;
use App\Models\PaymentChannel;
use App\Services\LicenseDeviceActivationService;
use App\Services\LicenseJwtService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

/**
 * License renewal from inside the app. The phone signs every call with its license token — still
 * accepted after it expired (the customer stays signed in while the license is renewed).
 */
class BillingController extends Controller
{
    public function __construct(
        private LicenseJwtService $jwt,
        private LicenseDeviceActivationService $activation,
    ) {}

    /** Plans, payment channels, the license's end date and this customer's recent payments. */
    public function show(Request $request): JsonResponse
    {
        [$license, $error] = $this->licenseFromToken($request);
        if ($error) {
            return $error;
        }

        return response()->json([
            'settings' => BillingSetting::current()->toApi(),
            'phone' => $license->appAccount?->phone,
            'license' => [
                'expires_at' => $license->expires_at?->toIso8601String(),
                'status' => $license->isRevoked() ? 'revoked' : ($license->isExpired() ? 'expired' : 'active'),
            ],
            'plans' => LicensePlan::query()->active()->get()->map->toApi()->values(),
            'channels' => PaymentChannel::query()->active()->get()->map->toApi()->values(),
            'payments' => LicensePayment::query()->where('license_id', $license->id)
                ->latest()->limit(10)->get()->map->toApi()->values(),
        ]);
    }

    /** "I paid": recorded as pending until an admin approves it on the portal. */
    public function submit(Request $request): JsonResponse
    {
        [$license, $error] = $this->licenseFromToken($request);
        if ($error) {
            return $error;
        }
        $data = $request->validate([
            'plan_id' => ['required', 'integer'],
            'channel_id' => ['required', 'integer'],
            'reference' => ['nullable', 'string', 'min:3', 'max:120'],
            'payer_phone' => ['nullable', 'string', 'max:32'],
        ]);
        $plan = LicensePlan::query()->where('is_active', true)->find($data['plan_id']);
        $channel = PaymentChannel::query()->where('is_active', true)->find($data['channel_id']);
        if ($plan === null || $channel === null) {
            return response()->json(['message' => 'That plan or payment channel is no longer available.'], 422);
        }
        $reference = isset($data['reference']) ? strtoupper(preg_replace('/\s+/', '', $data['reference'])) : null;
        if ($reference !== null && LicensePayment::query()->where('payment_channel_id', $channel->id)->where('reference', $reference)->exists()) {
            return response()->json(['message' => 'This transaction ID was already submitted.'], 422);
        }
        // One payment waits for approval at a time (stops double taps creating duplicates).
        if (LicensePayment::query()->where('license_id', $license->id)->where('status', LicensePayment::PENDING)->exists()) {
            return response()->json(['message' => 'Your payment is already waiting for approval.'], 409);
        }

        $payment = LicensePayment::query()->create([
            'license_id' => $license->id,
            'app_account_id' => $license->app_account_id,
            'license_plan_id' => $plan->id,
            'payment_channel_id' => $channel->id,
            'plan_name' => $plan->name,
            'days' => $plan->days,
            'amount' => $plan->price,
            'currency' => $plan->currency,
            'channel_name' => $channel->name,
            'reference' => $reference,
            // No number given: paid from the account's own phone.
            'payer_phone' => ($data['payer_phone'] ?? null) ?: $license->appAccount?->phone,
            'device_id' => trim((string) $request->input('device_id')),
            'status' => LicensePayment::PENDING,
        ]);

        return response()->json(['payment' => $payment->toApi()], 201);
    }

    /**
     * Switch this phone to another license key of the same account (e.g. a new key the admin
     * sold) without signing out. Returns a fresh token like /license/refresh.
     */
    public function switchKey(Request $request): JsonResponse
    {
        [$current, $error] = $this->licenseFromToken($request);
        if ($error) {
            return $error;
        }
        $data = $request->validate(['license_key' => ['required', 'string', 'min:4', 'max:256']]);
        $salt = (string) config('licensing.key_salt');
        $keyHash = hash('sha256', strtoupper(trim($data['license_key'])).$salt);
        /** @var License|null $license */
        $license = License::query()->where('key_hash', $keyHash)->first();
        if ($license === null) {
            return response()->json(['message' => 'Invalid license key'], 404);
        }
        if ($license->app_account_id !== null && (int) $license->app_account_id !== (int) $current->app_account_id) {
            return response()->json(['message' => 'License key does not match this account'], 403);
        }
        if ($license->isRevoked()) {
            return response()->json(['message' => 'License revoked'], 403);
        }
        if ($license->isExpired()) {
            return response()->json(['message' => 'License expired'], 403);
        }
        try {
            $token = $this->activation->activateAndIssueToken($license, trim((string) $request->input('device_id')));
        } catch (\RuntimeException $e) {
            if ($e->getMessage() === 'ACTIVATION_LIMIT') {
                return $this->activation->jsonActivationLimit();
            }
            throw $e;
        }

        return response()->json(['token' => $token, 'jwt_public_key' => $this->jwt->readPublicKeyPem()]);
    }

    /** @return array{0: ?License, 1: ?JsonResponse} */
    private function licenseFromToken(Request $request): array
    {
        $request->validate(['device_id' => ['required', 'string', 'max:128']]);
        $header = (string) $request->header('Authorization', '');
        $raw = str_starts_with($header, 'Bearer ') ? trim(substr($header, 7)) : '';
        if ($raw === '') {
            return [null, response()->json(['message' => 'Missing bearer token'], 401)];
        }
        try {
            $claims = $this->jwt->decode($raw, allowExpired: true);
        } catch (\InvalidArgumentException) {
            return [null, response()->json(['message' => 'Invalid token'], 401)];
        }
        if (($claims->did ?? '') !== trim((string) $request->input('device_id'))) {
            return [null, response()->json(['message' => 'Device mismatch'], 403)];
        }
        $license = License::query()->find((int) ($claims->lid ?? $claims->sub ?? 0));
        if ($license === null) {
            return [null, response()->json(['message' => 'License not found'], 404)];
        }

        return [$license, null];
    }
}
