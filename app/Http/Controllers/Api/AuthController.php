<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\Agent;
use App\Models\AppAccount;
use App\Models\License;
use App\Services\LicenseDeviceActivationService;
use App\Services\LicenseJwtService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class AuthController extends Controller
{
    public function __construct(
        private LicenseDeviceActivationService $activation,
        private LicenseJwtService $jwt,
    ) {}

    public function jwtPublicKey(): JsonResponse
    {
        try {
            return response()->json([
                'jwt_public_key' => $this->jwt->readPublicKeyPem(),
            ]);
        } catch (\RuntimeException $e) {
            return response()->json(['message' => $e->getMessage()], 500);
        }
    }

    public function login(Request $request): JsonResponse
    {
        $data = $request->validate([
            'phone' => ['required', 'string', 'max:32'],
            'password' => ['required', 'string', 'max:255'],
            'license_key' => ['nullable', 'string', 'min:4', 'max:256'],
            'device_id' => ['required', 'string', 'max:128'],
            'previous_device_id' => ['nullable', 'string', 'max:128'],
            'agent_code' => ['nullable', 'string', 'max:32'],
        ]);

        $salt = (string) config('licensing.key_salt');
        if ($salt === '') {
            return response()->json(['message' => 'Server license salt not configured'], 500);
        }

        $phone = AppAccount::normalizePhone($data['phone']);
        if (strlen($phone) < 8) {
            return response()->json(['message' => 'Invalid credentials'], 401);
        }

        /** @var AppAccount|null $account */
        $account = AppAccount::query()->where('phone', $phone)->first();
        if ($account === null || ! $account->verifyPassword($data['password'])) {
            return response()->json(['message' => 'Invalid credentials'], 401);
        }

        $keyGiven = trim((string) ($data['license_key'] ?? '')) !== '';
        if ($keyGiven) {
            $normalized = strtoupper(trim($data['license_key']));
            $keyHash = hash('sha256', $normalized.$salt);

            /** @var License|null $license */
            $license = License::query()->where('key_hash', $keyHash)->first();
            if ($license === null) {
                return response()->json(['message' => 'Invalid license key'], 404);
            }
            if ($license->app_account_id === null || (int) $license->app_account_id !== (int) $account->id) {
                return response()->json(['message' => 'License key does not match this account'], 403);
            }
            if ($license->isRevoked()) {
                return response()->json(['message' => 'License revoked'], 403);
            }
        } else {
            // Phone + password only: sign in on the account's license (active first, else the latest).
            // An expired one still signs in; the app keeps automation off until it is renewed.
            $license = License::accountLicense($account);
            if ($license === null) {
                return response()->json(['message' => 'No license on this account. Contact support.'], 403);
            }
        }

        $agentCode = trim((string) ($data['agent_code'] ?? ''));
        if ($agentCode !== '') {
            $agent = Agent::findActiveByCode($agentCode);
            if ($agent === null) {
                return response()->json(['message' => 'Unknown or inactive agent mark code'], 422);
            }
            if ((int) $account->agent_id !== (int) $agent->id) {
                $account->update(['agent_id' => $agent->id]);
            }
        }

        $deviceId = trim($data['device_id']);
        $previousDeviceId = trim((string) ($data['previous_device_id'] ?? ''));

        try {
            $token = $this->activation->activateAndIssueToken(
                $license,
                $deviceId,
                $previousDeviceId !== '' ? $previousDeviceId : null,
                allowExpiredLicense: true,
            );
        } catch (\RuntimeException $e) {
            if ($e->getMessage() === 'ACTIVATION_LIMIT') {
                return $this->activation->jsonActivationLimit();
            }

            return response()->json(['message' => $e->getMessage()], 500);
        } catch (\Throwable $e) {
            report($e);

            return response()->json(['message' => 'Login failed on server. Check license-server logs.'], 500);
        }

        try {
            $publicKey = $this->jwt->readPublicKeyPem();
        } catch (\RuntimeException $e) {
            return response()->json(['message' => $e->getMessage()], 500);
        }

        return response()->json([
            'token' => $token,
            'jwt_public_key' => $publicKey,
            'account' => [
                'username' => $account->username,
                'phone' => $account->phone,
                'exchange_number' => $account->exchange_number,
                'must_change_password' => (bool) $account->must_change_password,
            ],
        ]);
    }

    /** The user replaces the portal-issued password with their own (first sign-in). */
    public function changePassword(Request $request): JsonResponse
    {
        $data = $request->validate([
            'phone' => ['required', 'string', 'max:32'],
            'current_password' => ['required', 'string', 'max:255'],
            'new_password' => ['required', 'string', 'min:6', 'max:255', 'different:current_password'],
        ]);

        $phone = AppAccount::normalizePhone($data['phone']);
        /** @var AppAccount|null $account */
        $account = strlen($phone) >= 8 ? AppAccount::query()->where('phone', $phone)->first() : null;
        if ($account === null || ! $account->verifyPassword($data['current_password'])) {
            return response()->json(['message' => 'Invalid credentials'], 401);
        }

        $account->update([
            'password' => $data['new_password'],
            'must_change_password' => false,
        ]);

        return response()->json(['ok' => true]);
    }
}
