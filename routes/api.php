<?php

use App\Http\Controllers\Api\AuthController;
use App\Http\Controllers\Api\DeviceStatusController;
use App\Http\Controllers\Api\BillingController;
use App\Http\Controllers\Api\LicenseController;
use App\Http\Controllers\Api\UsageController;
use App\Http\Controllers\Api\UssdFlowController;
use Illuminate\Support\Facades\Route;

Route::prefix('v1')->group(function (): void {
    Route::get('/auth/jwt-public-key', [AuthController::class, 'jwtPublicKey']);
    Route::post('/auth/login', [AuthController::class, 'login']);
    Route::post('/auth/change-password', [AuthController::class, 'changePassword'])->middleware('throttle:10,1');
    Route::post('/license/activate', [LicenseController::class, 'activate']);
    Route::post('/license/refresh', [LicenseController::class, 'refresh']);
    // In-app renewal: the license token (even expired) signs these calls.
    Route::post('/billing', [BillingController::class, 'show'])->middleware('throttle:30,1');
    Route::post('/billing/payments', [BillingController::class, 'submit'])->middleware('throttle:10,1');
    Route::post('/license/switch', [BillingController::class, 'switchKey'])->middleware('throttle:10,1');
    Route::post('/usage/sync', [UsageController::class, 'sync']);
    Route::post('/device/heartbeat', [DeviceStatusController::class, 'heartbeat'])->middleware('throttle:30,1');
    Route::get('/ussd-flows', [UssdFlowController::class, 'index'])->middleware('throttle:30,1');
});
