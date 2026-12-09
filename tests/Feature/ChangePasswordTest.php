<?php

namespace Tests\Feature;

use App\Models\AppAccount;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Tests\TestCase;

class ChangePasswordTest extends TestCase
{
    use RefreshDatabase;

    private function account(): AppAccount
    {
        return AppAccount::query()->create([
            'phone' => '252634000000',
            'username' => 'Mustaqbal',
            'password' => 'portal123',
            'must_change_password' => true,
        ]);
    }

    public function test_user_replaces_portal_password_with_their_own(): void
    {
        $account = $this->account();

        $this->postJson('/api/v1/auth/change-password', [
            'phone' => '252634000000',
            'current_password' => 'portal123',
            'new_password' => 'mine4567',
        ])->assertOk();

        $account->refresh();
        $this->assertTrue($account->verifyPassword('mine4567'));
        $this->assertFalse($account->verifyPassword('portal123'));
        $this->assertFalse($account->must_change_password);
    }

    public function test_wrong_current_password_is_rejected(): void
    {
        $account = $this->account();

        $this->postJson('/api/v1/auth/change-password', [
            'phone' => '252634000000',
            'current_password' => 'nope',
            'new_password' => 'mine4567',
        ])->assertStatus(401);

        $this->assertTrue($account->refresh()->verifyPassword('portal123'));
    }

    public function test_new_password_must_differ_and_be_long_enough(): void
    {
        $this->account();

        $this->postJson('/api/v1/auth/change-password', [
            'phone' => '252634000000',
            'current_password' => 'portal123',
            'new_password' => 'portal123',
        ])->assertStatus(422);

        $this->postJson('/api/v1/auth/change-password', [
            'phone' => '252634000000',
            'current_password' => 'portal123',
            'new_password' => '123',
        ])->assertStatus(422);
    }
}
