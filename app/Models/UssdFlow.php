<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Builder;
use Illuminate\Database\Eloquent\Model;

class UssdFlow extends Model
{
    public const STEP_TYPES = [
        'dial' => 'Dial code',
        'pin1' => 'Service PIN (wallet PIN)',
        'pin2' => 'Admin PIN',
        'bank_pin' => 'Bank PIN',
        'input' => 'Type text / menu number',
        'recipient' => 'Recipient number {RECIPIENT}',
        'amount' => 'Amount {AMOUNT}',
        'confirm' => 'Answer "Haa" (1)',
    ];

    /** {PIN} = Service PIN, {PIN2} = Admin PIN (per flow), {BANK_PIN} = the app's saved Bank PIN. */
    public const PLACEHOLDERS = ['{RECIPIENT}', '{AMOUNT}', '{PIN}', '{PIN2}', '{BANK_PIN}'];

    /** Placeholders a receipt SMS template may use. {AMOUNT} is required: it is what the phone reads. */
    public const SMS_PLACEHOLDERS = ['{AMOUNT}', '{BALANCE}', '{RECIPIENT}', '{NAME}', '{ANY}'];

    /** Currency of a channel's {AMOUNT}: USD is checked against the amount sent; SLSH is not. */
    public const SMS_CURRENCIES = ['USD', 'SLSH'];

    /** Placeholders a balance-screen template may use. {BALANCE} is required. */
    public const BALANCE_PLACEHOLDERS = ['{BALANCE}', '{ANY}'];

    /** Placeholders a success-message template may use; {AMOUNT} is required. */
    public const RECEIPT_PLACEHOLDERS = ['{AMOUNT}', '{NAME}', '{RECIPIENT}', '{TXN}', '{BALANCE}', '{ANY}'];

    /** Where a flow sends money. */
    public const DESTINATION_TYPES = ['merchant' => 'Merchant', 'phone' => 'Phone number', 'bank' => 'Bank'];

    /** Balance check steps use the same types as transfer steps. */
    public const BALANCE_STEP_TYPES = [
        'dial' => 'Dial code',
        'pin1' => 'Service PIN (wallet PIN)',
        'pin2' => 'Admin PIN',
        'bank_pin' => 'Bank PIN',
        'input' => 'Type text / menu number',
        'confirm' => 'Answer "Haa" (1)',
    ];

    /** Transfer step types that are just a fixed placeholder; stored as an 'input' step. */
    public const PLACEHOLDER_STEPS = ['recipient' => '{RECIPIENT}', 'amount' => '{AMOUNT}'];

    /** Step value the phone sends for a PIN / confirm step. */
    public const STEP_TOKENS = ['pin1' => '{PIN}', 'pin2' => '{PIN2}', 'bank_pin' => '{BANK_PIN}', 'confirm' => '1'];

    /** Built into the app — a portal flow can't take these keys. */
    public const RESERVED_KEYS = ['bank', 'phone'];

    protected $fillable = [
        'key',
        'company',
        'name',
        'description',
        'steps',
        'recipient_label',
        'destination_type',
        'receipt_formats',
        'pin2_label',
        'success_words',
        'failure_words',
        'sms_words',
        'sms_channels',
        'balance_code',
        'balance_mode',
        'balance_steps',
        'balance_pin',
        'balance_formats',
        'min_transfer',
        'is_active',
        'sort_order',
    ];

    protected function casts(): array
    {
        return [
            'steps' => 'array',
            'sms_channels' => 'array',
            'balance_steps' => 'array',
            'min_transfer' => 'decimal:2',
            'is_active' => 'boolean',
            'sort_order' => 'integer',
        ];
    }

    public function scopeActive(Builder $query): Builder
    {
        return $query->where('is_active', true)->orderBy('sort_order')->orderBy('id');
    }

    /** One phrase per line → trimmed, lower-case, no blanks. */
    public static function wordList(?string $text): array
    {
        $lines = preg_split('/\R/', (string) $text) ?: [];

        return array_values(array_filter(array_map(
            fn (string $l) => mb_strtolower(trim($l)),
            $lines,
        ), fn (string $l) => $l !== ''));
    }

    /** One template per line, trimmed, blanks dropped (case kept — unlike [wordList]). */
    public static function lineList(?string $text): array
    {
        return array_values(array_filter(array_map('trim', preg_split('/\R/', (string) $text) ?: []), fn ($l) => $l !== ''));
    }

    /** Company settings from config/ussd_flows.php (label, own_balance_check, defaults). */
    public static function companies(): array
    {
        return config('ussd_flows.companies', []);
    }

    public function companyLabel(): string
    {
        return self::companies()[$this->company]['label'] ?? ucfirst((string) $this->company);
    }

    public function usesPlaceholder(string $placeholder): bool
    {
        foreach ($this->steps ?? [] as $step) {
            if (str_contains((string) ($step['value'] ?? ''), $placeholder)) {
                return true;
            }
        }

        return false;
    }

    /** Admin PIN (per flow, entered in the app). */
    public function needsPin2(): bool
    {
        return $this->usesPlaceholder('{PIN2}')
            || collect($this->steps ?? [])->contains(fn ($s) => ($s['type'] ?? '') === 'pin2');
    }

    /** The app's saved Bank PIN. */
    public function usesBankPin(): bool
    {
        return $this->usesPlaceholder('{BANK_PIN}')
            || collect($this->steps ?? [])->contains(fn ($s) => ($s['type'] ?? '') === 'bank_pin');
    }

    /** Lines as the phone runs them (same format as the app's built-in templates). */
    public function previewLines(): array
    {
        return array_map(fn (array $s) => match ($s['type'] ?? '') {
            'pin1' => '{PIN}',
            'pin2' => '{PIN2}',
            'bank_pin' => '{BANK_PIN}',
            'confirm' => '1',
            default => (string) ($s['value'] ?? ''),
        }, $this->steps ?? []);
    }

    public function toApi(): array
    {
        return [
            'key' => $this->key,
            'company' => $this->company ?: 'telesom',
            'name' => $this->name,
            'description' => $this->description,
            'steps' => array_map(fn (array $s) => [
                'type' => $s['type'],
                'value' => $s['value'] ?? null,
            ], $this->steps ?? []),
            'needs_recipient' => $this->usesPlaceholder('{RECIPIENT}'),
            'recipient_label' => $this->recipient_label ?: 'Recipient',
            'needs_pin2' => $this->needsPin2(),
            'pin2_label' => $this->pin2_label ?: 'Admin PIN',
            'needs_bank_pin' => $this->usesBankPin(),
            'success_words' => self::wordList($this->success_words),
            'failure_words' => self::wordList($this->failure_words),
            'sms_words' => self::wordList($this->sms_words),
            // Empty = the app's built-in 898 / 222 receipts (or sms_words).
            'sms_channels' => array_values(array_map(fn (array $c) => [
                'sender' => (string) $c['sender'],
                'format' => (string) $c['format'],
                'currency' => (string) ($c['currency'] ?? 'USD'),
            ], $this->sms_channels ?? [])),
            // Empty = the app's own balance check (*800#) and $0.50 minimum.
            // Lines the phone dials for the balance: long = one per step, {PIN} = Service PIN.
            'balance_code' => $this->balanceScript(),
            'balance_mode' => $this->balanceMode(),
            // Button that closes the balance screen.
            'balance_finish' => $this->balanceMode() === 'long' ? 'ok' : 'cancel',
            'balance_formats' => self::lineList($this->balance_formats),
            'destination_type' => (string) ($this->destination_type ?? ''),
            // Success message: read the amount, receiver name, number and Tix after a transfer.
            'receipt_formats' => self::lineList($this->receipt_formats),
            'min_transfer' => $this->min_transfer !== null ? (string) $this->min_transfer : null,
        ];
    }

    /** Short transfer = one code + its popup PIN; long = menu steps. */
    public function transferMode(): string
    {
        return count($this->steps ?? []) <= 2 ? 'short' : 'long';
    }

    public function balanceMode(): string
    {
        return $this->balance_mode === 'long' ? 'long' : 'short';
    }

    /** "*340*1#" (short) or "*111#\n1\n2\n{PIN}" (long). Empty = the app's built-in check. */
    public function balanceScript(): string
    {
        $steps = $this->balance_steps ?? [];
        if ($steps !== [] && $this->balanceMode() === 'short'
            && (count($steps) === 1 || (count($steps) === 2 && ($steps[1]['type'] ?? '') === 'pin1'))) {
            // One code + Service PIN: the PIN goes into the popup (the proven short path).
            return (string) ($steps[0]['value'] ?? '');
        }
        if ($steps !== [] || $this->balanceMode() === 'long') {
            return implode("\n", array_map(
                fn (array $s) => self::STEP_TOKENS[$s['type'] ?? ''] ?? (string) ($s['value'] ?? ''),
                $this->balance_steps ?? []
            ));
        }
        $code = (string) ($this->balance_code ?? '');
        $pin = $this->balance_pin ?: 'pin1';
        // Service PIN: typed into the popup (or already inside the code as {PIN}). Others follow as step 2.
        if ($code === '' || $pin === 'pin1' || str_contains($code, '{')) {
            return $code;
        }

        return $code."\n".self::STEP_TOKENS[$pin];
    }

    /** Active flows as sent to phones. */
    public static function catalog(): array
    {
        return self::query()->active()->get()->map->toApi()->all();
    }

    /** Changes whenever anything a phone would download changes. */
    public static function catalogVersion(): string
    {
        return substr(sha1(json_encode(self::catalog())), 0, 16);
    }
}
