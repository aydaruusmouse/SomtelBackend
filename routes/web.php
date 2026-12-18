<?php

use App\Http\Controllers\Agent\AuthController as AgentAuthController;
use App\Http\Controllers\Agent\CustomerController as AgentCustomerController;
use App\Http\Controllers\Agent\DashboardController as AgentDashboardController;
use App\Http\Controllers\Portal\AgentController;
use App\Http\Controllers\Portal\AppUpdateController;
use App\Http\Controllers\Portal\AuthController;
use App\Http\Controllers\Portal\BillingController;
use App\Http\Controllers\Portal\CustomerController;
use App\Http\Controllers\Portal\DashboardController;
use App\Http\Controllers\Portal\DeviceController;
use App\Http\Controllers\Portal\UssdFlowController;
use App\Http\Controllers\UpdateManifestController;
use Illuminate\Support\Facades\Route;

Route::get('/', function () {
    if (auth('agent')->check()) {
        return redirect()->route('agent.dashboard');
    }

    return auth()->check()
        ? redirect()->route('portal.dashboard')
        : redirect()->route('portal.login');
});

// Self-update manifest the Nasiye app checks (empty when the release is paused on the portal).
Route::get('/updates/latest.json', UpdateManifestController::class)->name('updates.manifest');

Route::get('/portal/login', [AuthController::class, 'showLogin'])
    ->middleware('guest')
    ->name('portal.login');
Route::post('/portal/login', [AuthController::class, 'login'])
    ->middleware('guest');

Route::get('/agent/login', [AgentAuthController::class, 'showLogin'])
    ->middleware('guest:agent')
    ->name('agent.login');
Route::post('/agent/login', [AgentAuthController::class, 'login'])
    ->middleware('guest:agent');

Route::middleware('auth')->group(function (): void {
    Route::post('/portal/logout', [AuthController::class, 'logout'])->name('portal.logout');

    Route::prefix('portal')->name('portal.')->group(function (): void {
        Route::get('/', DashboardController::class)->name('dashboard');
        Route::get('/customers', [CustomerController::class, 'index'])->name('customers.index');
        Route::get('/customers/create', [CustomerController::class, 'create'])->name('customers.create');
        Route::post('/customers', [CustomerController::class, 'store'])->name('customers.store');
        Route::get('/customers/{customer}', [CustomerController::class, 'show'])->name('customers.show');
        Route::put('/customers/{customer}', [CustomerController::class, 'update'])->name('customers.update');
        Route::post('/licenses/{license}/revoke', [CustomerController::class, 'revokeLicense'])->name('licenses.revoke');
        Route::post('/licenses/{license}/activate', [CustomerController::class, 'activateLicense'])->name('licenses.activate');
        Route::post('/licenses/{license}/extend', [CustomerController::class, 'extendLicense'])->name('licenses.extend');
        Route::post('/licenses/{license}/add-days', [CustomerController::class, 'addDays'])->name('licenses.add-days');
        Route::get('/billing', [BillingController::class, 'index'])->name('billing.index');
        Route::post('/billing/payments/record', [BillingController::class, 'record'])->name('billing.record');
        Route::post('/billing/payments/{payment}/approve', [BillingController::class, 'approve'])->name('billing.approve');
        Route::post('/billing/payments/{payment}/reject', [BillingController::class, 'reject'])->name('billing.reject');
        Route::post('/billing/settings', [BillingController::class, 'saveSettings'])->name('billing.settings.save');
        Route::post('/billing/plans', [BillingController::class, 'savePlan'])->name('billing.plans.save');
        Route::post('/billing/plans/{plan}/delete', [BillingController::class, 'deletePlan'])->name('billing.plans.delete');
        Route::post('/billing/channels', [BillingController::class, 'saveChannel'])->name('billing.channels.save');
        Route::post('/billing/channels/{channel}/delete', [BillingController::class, 'deleteChannel'])->name('billing.channels.delete');
        Route::post('/licenses/{license}/reset-activations', [CustomerController::class, 'resetLicenseActivations'])->name('licenses.reset-activations');

        Route::get('/devices', [DeviceController::class, 'index'])->name('devices.index');
        Route::get('/devices/{device}', [DeviceController::class, 'show'])->name('devices.show');

        Route::get('/ussd-flows', [UssdFlowController::class, 'index'])->name('ussd-flows.index');
        Route::get('/ussd-flows/create', [UssdFlowController::class, 'create'])->name('ussd-flows.create');
        Route::post('/ussd-flows', [UssdFlowController::class, 'store'])->name('ussd-flows.store');
        Route::get('/ussd-flows/{ussdFlow}/edit', [UssdFlowController::class, 'edit'])->name('ussd-flows.edit');
        Route::put('/ussd-flows/{ussdFlow}', [UssdFlowController::class, 'update'])->name('ussd-flows.update');
        Route::post('/ussd-flows/{ussdFlow}/toggle-active', [UssdFlowController::class, 'toggleActive'])->name('ussd-flows.toggle-active');
        Route::delete('/ussd-flows/{ussdFlow}', [UssdFlowController::class, 'destroy'])->name('ussd-flows.destroy');

        Route::get('/app-updates', [AppUpdateController::class, 'index'])->name('app-updates.index');
        Route::post('/app-updates/mode', [AppUpdateController::class, 'setMode'])->name('app-updates.mode');
        Route::post('/app-updates/testers/{customer}', [AppUpdateController::class, 'toggleTester'])->name('app-updates.tester');

        Route::get('/agents', [AgentController::class, 'index'])->name('agents.index');
        Route::get('/agents/create', [AgentController::class, 'create'])->name('agents.create');
        Route::post('/agents', [AgentController::class, 'store'])->name('agents.store');
        Route::get('/agents/{agent}', [AgentController::class, 'show'])->name('agents.show');
        Route::put('/agents/{agent}', [AgentController::class, 'update'])->name('agents.update');
        Route::post('/agents/{agent}/toggle-active', [AgentController::class, 'toggleActive'])->name('agents.toggle-active');
    });
});

Route::middleware(['auth:agent', 'agent.active'])->group(function (): void {
    Route::post('/agent/logout', [AgentAuthController::class, 'logout'])->name('agent.logout');

    Route::prefix('agent')->name('agent.')->group(function (): void {
        Route::get('/', AgentDashboardController::class)->name('dashboard');
        Route::get('/customers', [AgentCustomerController::class, 'index'])->name('customers.index');
        Route::get('/customers/create', [AgentCustomerController::class, 'create'])->name('customers.create');
        Route::post('/customers', [AgentCustomerController::class, 'store'])->name('customers.store');
        Route::get('/customers/{customer}', [AgentCustomerController::class, 'show'])->name('customers.show');
    });
});
