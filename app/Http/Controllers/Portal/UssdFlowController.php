<?php

namespace App\Http\Controllers\Portal;

use App\Support\ListFilter;
use App\Http\Controllers\Controller;
use App\Models\UssdFlow;
use Illuminate\Http\RedirectResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\Rule;
use Illuminate\Validation\ValidationException;
use Illuminate\View\View;

/**
 * "USSD flows": transfer automations built here and downloaded by every phone, so a new Telesom
 * code (e.g. merchant *805*) needs no app release.
 */
class UssdFlowController extends Controller
{
    public function index(Request $request): View
    {
        $company = $this->companyFrom($request);

        return view('portal.ussd-flows.index', [
            'company' => $company,
            'companies' => UssdFlow::companies(),
            'counts' => UssdFlow::query()->selectRaw('company, count(*) as n')->groupBy('company')->pluck('n', 'company'),
            'flows' => ListFilter::from($request)->apply(UssdFlow::query()->where('company', $company), ['name', 'key', 'description', 'steps', 'balance_steps'])->orderBy('sort_order')->orderBy('id')->get(),
        ]);
    }

    /** Tab / new-flow company from ?company=, falling back to the default company. */
    private function companyFrom(Request $request): string
    {
        $c = (string) $request->query('company', '');

        return array_key_exists($c, UssdFlow::companies()) ? $c : config('ussd_flows.default_company', 'telesom');
    }

    public function create(Request $request): View
    {
        $company = $this->companyFrom($request);

        return view('portal.ussd-flows.form', ['flow' => new UssdFlow(array_merge([
            'is_active' => true,
            'steps' => [['type' => 'dial', 'value' => ''], ['type' => 'pin1', 'value' => null]],
        ], self::companyDefaults($company)))]);
    }

    /** Starting fields for a new flow of [$company] — see config/ussd_flows.php. */
    public static function companyDefaults(string $company): array
    {
        $c = UssdFlow::companies()[$company] ?? [];
        $own = (bool) ($c['own_balance_check'] ?? false);

        return [
            'company' => $company,
            'sms_channels' => $c['sms_channels'] ?? [],
            'balance_code' => $own ? ($c['balance_code'] ?? null) : null,
            'balance_mode' => $own ? ($c['balance_mode'] ?? 'short') : 'short',
            'balance_steps' => $own ? ($c['balance_steps'] ?? ($c['balance_presets'][$c['balance_mode'] ?? 'short'] ?? null)) : null,
            'balance_presets' => $own ? ($c['balance_presets'] ?? []) : [],
            'balance_formats' => $own ? implode("\n", $c['balance_formats'] ?? []) : null,
            'min_transfer' => $own ? ($c['min_transfer'] ?? null) : null,
        ];
    }

    public function store(Request $request): RedirectResponse
    {
        $flow = UssdFlow::query()->create($this->validated($request, null));

        return redirect()->route('portal.ussd-flows.index', ['company' => $flow->company])
            ->with('status', "Flow “{$flow->name}” saved — phones pick it up with their next report.");
    }

    public function edit(UssdFlow $ussdFlow): View
    {
        return view('portal.ussd-flows.form', ['flow' => $ussdFlow]);
    }

    public function update(Request $request, UssdFlow $ussdFlow): RedirectResponse
    {
        $ussdFlow->update($this->validated($request, $ussdFlow));

        return redirect()->route('portal.ussd-flows.index', ['company' => $ussdFlow->company])
            ->with('status', "Flow “{$ussdFlow->name}” updated — phones pick it up with their next report.");
    }

    public function toggleActive(UssdFlow $ussdFlow): RedirectResponse
    {
        $ussdFlow->update(['is_active' => ! $ussdFlow->is_active]);

        return back()->with('status', $ussdFlow->is_active
            ? "“{$ussdFlow->name}” is on."
            : "“{$ussdFlow->name}” is off — phones using it stop sending until another method is chosen.");
    }

    public function destroy(UssdFlow $ussdFlow): RedirectResponse
    {
        $name = $ussdFlow->name;
        $company = $ussdFlow->company;
        $ussdFlow->delete();

        return redirect()->route('portal.ussd-flows.index', ['company' => $company])
            ->with('status', "Flow “{$name}” deleted.");
    }

    private function validated(Request $request, ?UssdFlow $existing): array
    {
        $rules = [
            'company' => ['nullable', Rule::in(array_keys(UssdFlow::companies()))],
            'name' => ['required', 'string', 'max:60'],
            'description' => ['nullable', 'string', 'max:255'],
            'recipient_label' => ['nullable', 'string', 'max:40'],
            'pin2_label' => ['nullable', 'string', 'max:40'],
            'success_words' => ['nullable', 'string', 'max:2000'],
            'failure_words' => ['nullable', 'string', 'max:2000'],
            'sms_words' => ['nullable', 'string', 'max:2000'],
            'sms_channels' => ['nullable', 'array', 'max:10'],
            'balance_code' => ['nullable', 'string', 'max:60'],
            'balance_mode' => ['nullable', Rule::in(['short', 'long'])],
            'balance_steps' => ['nullable', 'array', 'max:10'],
            'balance_steps.*.type' => ['required', Rule::in(array_keys(UssdFlow::BALANCE_STEP_TYPES))],
            'balance_steps.*.value' => ['nullable', 'string', 'max:60'],
            'balance_pin' => ['nullable', Rule::in(['pin1', 'pin2', 'bank_pin'])],
            'destination_type' => ['nullable', Rule::in(array_keys(UssdFlow::DESTINATION_TYPES))],
            'receipt_formats' => ['nullable', 'string', 'max:2000'],
            'balance_formats' => ['nullable', 'string', 'max:2000'],
            'min_transfer' => ['nullable', 'numeric', 'min:0.01', 'max:100000'],
            'sms_channels.*.sender' => ['nullable', 'string', 'max:120'],
            'sms_channels.*.format' => ['nullable', 'string', 'max:2000'],
            'sms_channels.*.currency' => ['nullable', Rule::in(UssdFlow::SMS_CURRENCIES)],
            'is_active' => ['nullable', 'boolean'],
            'sort_order' => ['nullable', 'integer', 'min:0', 'max:999'],
            'steps' => ['required', 'array', 'min:2', 'max:15'],
            'steps.*.type' => ['required', Rule::in(array_keys(UssdFlow::STEP_TYPES))],
            'steps.*.value' => ['nullable', 'string', 'max:120'],
        ];
        if ($existing === null) {
            // The key is what phones store as their chosen method — fixed once created.
            $rules['key'] = [
                'required', 'string', 'regex:/^[a-z0-9][a-z0-9_-]{1,39}$/',
                Rule::notIn(UssdFlow::RESERVED_KEYS), 'unique:ussd_flows,key',
            ];
        }
        $data = $request->validate($rules, [
            'key.regex' => 'Use 2–40 lower-case letters, digits, - or _ (e.g. merchant).',
            'key.not_in' => '“bank” and “phone” are the app’s built-in methods.',
        ]);

        $steps = $this->checkSteps($data['steps']);
        $sms = (string) ($data['sms_words'] ?? '');
        foreach (UssdFlow::wordList($sms) as $word) {
            // The incoming deposit SMS says "u sariftay" — treating it as a receipt would mark
            // unsent transfers as sent.
            if (str_contains($word, 'sariftay')) {
                throw ValidationException::withMessages([
                    'sms_words' => '“sariftay” is in the deposit SMS, not a transfer receipt.',
                ]);
            }
        }

        $channels = $this->checkChannels($data['sms_channels'] ?? []);
        $data['company'] = $data['company'] ?? 'telesom';
        // Companies without their own balance check (Telesom) use the app's built-in one (*800#).
        $ownBalance = (bool) (UssdFlow::companies()[$data['company']]['own_balance_check'] ?? false);
        if (! $ownBalance) {
            $data['balance_code'] = $data['balance_formats'] = $data['min_transfer'] = null;
            $data['balance_steps'] = null;
            $data['balance_mode'] = 'short';
        }
        $balanceMode = ($data['balance_mode'] ?? 'short') === 'long' ? 'long' : 'short';
        // Short and long both keep their steps; short closes the balance screen with Cancel, long with OK.
        $balanceSteps = $this->checkBalanceSteps($data['balance_steps'] ?? []);
        if ($balanceSteps !== []) {
            $data['balance_code'] = '*0#';
        } elseif ($balanceMode === 'long') {
            $data['balance_code'] = '';
        }
        [$balanceCode, $balanceFormats] = $this->checkBalance($data);
        if ($balanceSteps !== []) {
            $balanceCode = $balanceSteps[0]['value'];
            $pinStep = collect($balanceSteps)->first(fn ($s) => in_array($s['type'], ['pin1', 'pin2', 'bank_pin'], true));
            $data['balance_pin'] = $pinStep['type'] ?? 'pin1';
        } elseif ($balanceMode === 'long') {
            $balanceCode = '';
        }

        $out = [
            'company' => $data['company'],
            'name' => trim($data['name']),
            'description' => $data['description'] ?? null,
            'recipient_label' => $data['recipient_label'] ?? null,
            'pin2_label' => $data['pin2_label'] ?? null,
            'success_words' => $data['success_words'] ?? null,
            'failure_words' => $data['failure_words'] ?? null,
            'sms_words' => $sms ?: null,
            'sms_channels' => $channels === [] ? null : $channels,
            'balance_code' => $balanceCode === '' ? null : $balanceCode,
            'balance_mode' => $balanceMode,
            'balance_pin' => $data['balance_pin'] ?? 'pin1',
            'destination_type' => $data['destination_type'] ?? null,
            'receipt_formats' => $this->checkReceiptFormats($data['receipt_formats'] ?? ''),
            'balance_steps' => $balanceSteps === [] ? null : $balanceSteps,
            'balance_formats' => $balanceFormats === [] ? null : implode("
", $balanceFormats),
            'min_transfer' => isset($data['min_transfer']) && $data['min_transfer'] !== '' ? round((float) $data['min_transfer'], 2) : null,
            'is_active' => (bool) ($data['is_active'] ?? false),
            'sort_order' => (int) ($data['sort_order'] ?? 0),
            'steps' => $steps,
        ];
        if (isset($data['key'])) {
            $out['key'] = $data['key'];
        }

        return $out;
    }

    /**
     * Long balance check: dial code, then menu numbers and the Service PIN, one per step
     * (e.g. *111# -> 1 -> 2 -> Service PIN). The phone reads the balance screen and taps OK.
     */
    private function checkBalanceSteps(array $rows): array
    {
        $steps = [];
        $pins = ['pin1', 'pin2', 'bank_pin'];
        foreach (array_values($rows) as $row) {
            $type = (string) ($row['type'] ?? '');
            $value = preg_replace('/\s+/', '', (string) ($row['value'] ?? ''));
            if (in_array($type, $pins, true) || $type === 'confirm') {
                $steps[] = ['type' => $type, 'value' => ''];
            } elseif ($value !== '' || ($type === 'dial' && $steps === [])) {
                $steps[] = ['type' => $type, 'value' => $value];
            }
        }
        if ($steps === []) {
            return [];
        }
        foreach ($steps as $i => $s) {
            $n = $i + 1;
            if ($i === 0 && ($s['type'] !== 'dial' || ! preg_match('/^\*[0-9*]*(\{PIN\}[0-9*]*)?#$/', $s['value']))) {
                throw ValidationException::withMessages(['balance_steps' => $s['type'] === 'dial'
                    ? 'Balance check step 1: type the dial code in the box next to “Dial code” (e.g. *111#).'
                    : 'Balance check step 1 must be “Dial code” with its code (e.g. *111#).']);
            }
            if ($i > 0 && $s['type'] === 'dial') {
                throw ValidationException::withMessages(['balance_steps' => "Step $n: only step 1 is a dial code."]);
            }
            if ($s['type'] === 'input' && ! preg_match('/^[0-9*#]{1,20}$/', $s['value'])) {
                throw ValidationException::withMessages(['balance_steps' => "Step $n: a menu number is digits only (e.g. 1)."]);
            }
        }
        $pinInCode = str_contains($steps[0]['value'], '{PIN}');
        if (count($steps) < 2 && ! $pinInCode) {
            throw ValidationException::withMessages(['balance_steps' => 'A balance check needs the dial code and at least one more step.']);
        }
        if (! $pinInCode && ! collect($steps)->contains(fn ($s) => in_array($s['type'], $pins, true))) {
            throw ValidationException::withMessages(['balance_steps' => 'Add a PIN step (Service PIN, Admin PIN or Bank PIN).']);
        }

        return $steps;
    }

    /** Success message templates: one per line, {AMOUNT} required, known placeholders only. */
    private function checkReceiptFormats(string $raw): ?string
    {
        $lines = [];
        foreach (UssdFlow::lineList($raw) as $n => $line) {
            $line = preg_replace('/[ \t]+/', ' ', $line);
            preg_match_all('/\{[^}]*\}/', $line, $m);
            foreach ($m[0] as $ph) {
                if (! in_array($ph, UssdFlow::RECEIPT_PLACEHOLDERS, true)) {
                    throw ValidationException::withMessages(['receipt_formats' => 'Line '.($n + 1).": unknown placeholder $ph. Use ".implode(' ', UssdFlow::RECEIPT_PLACEHOLDERS).'.']);
                }
            }
            if (substr_count($line, '{AMOUNT}') !== 1) {
                throw ValidationException::withMessages(['receipt_formats' => 'Line '.($n + 1).': each line needs {AMOUNT} exactly once.']);
            }
            $lines[] = $line;
        }

        return $lines === [] ? null : implode("\n", $lines);
    }

    /**
     * Balance check: the wallet's own code (PIN is typed into its popup) and the templates that read
     * the dollar balance from its screen — and from the transfer's last screen, to send again.
     */
    private function checkBalance(array $data): array
    {
        $errors = [];
        $code = preg_replace('/\s+/', '', (string) ($data['balance_code'] ?? ''));
        if ($code !== '' && ! preg_match('/^\*[0-9*]*(\{PIN\}[0-9*]*)?#$/', $code)) {
            $errors['balance_code'] = 'A balance code starts with * and ends with # (e.g. *340*1# or *340*1*{PIN}#).';
        }
        $formats = [];
        foreach (UssdFlow::lineList($data['balance_formats'] ?? '') as $n => $line) {
            $line = preg_replace('/[ \t]+/', ' ', $line);
            preg_match_all('/\{[^}]*\}/', $line, $m);
            foreach ($m[0] as $ph) {
                if (! in_array($ph, UssdFlow::BALANCE_PLACEHOLDERS, true)) {
                    $errors['balance_formats'] = 'Line '.($n + 1).": unknown placeholder $ph. Use {BALANCE} and {ANY}.";
                }
            }
            if (substr_count($line, '{BALANCE}') !== 1) {
                $errors['balance_formats'] = 'Line '.($n + 1).': each line needs {BALANCE} exactly once.';
            } elseif (mb_strlen(preg_replace('/[^\pL]/u', '', preg_replace('/\{[^}]*\}/', '', $line))) < 3) {
                $errors['balance_formats'] = 'Line '.($n + 1).': add the words around the balance too (e.g. “Dollar:”).';
            }
            $formats[] = $line;
        }
        $formatsOptional = (bool) (UssdFlow::companies()[$data['company'] ?? '']['formats_optional'] ?? false);
        if ($code !== '' && $formats === [] && ! $formatsOptional) {
            // Without a format the app would guess the largest number on screen (could be the Shilling figure).
            $errors['balance_formats'] = 'Add at least one balance format for this balance code (e.g. Dollar: ${BALANCE}).';
        }
        if ($errors !== []) {
            throw ValidationException::withMessages($errors);
        }

        return [$code, $formats];
    }

    /**
     * Receipt SMS channels: each is a sender name as it shows on the phone (898, 222, eDahab-USD …)
     * with that sender's message format. Rows left fully empty are dropped.
     */
    private function checkChannels(array $raw): array
    {
        $errors = [];
        $out = [];
        foreach (array_values($raw) as $i => $c) {
            $sender = trim((string) ($c['sender'] ?? ''));
            $format = trim(preg_replace('/[ \t]+/', ' ', (string) ($c['format'] ?? '')));
            if ($sender === '' && $format === '') {
                continue;
            }
            $n = $i + 1;
            // Several senders may share one channel: "eDahab-USD, eDahab-SHL".
            $senders = array_values(array_filter(array_map('trim', preg_split('/[,;]+/', $sender))));
            foreach ($senders === [] ? [''] : $senders as $s) {
                if (! preg_match('/^[A-Za-z0-9][A-Za-z0-9 ._-]{0,29}$/', $s)) {
                    $errors["sms_channels.$i.sender"] = "Channel $n: sender name as the phone shows it, e.g. 898 or eDahab-USD (letters, digits, - _ .). Separate several with commas.";
                }
            }
            $sender = implode(', ', $senders);
            // Several formats may share one channel: one per line, the first that matches wins.
            $lines = array_values(array_filter(array_map('trim', preg_split('/\R+/', $format))));
            $format = implode("\n", $lines);
            if ($lines === []) {
                $errors["sms_channels.$i.format"] = "Channel $n needs a message format.";
            }
            foreach ($lines as $format) {
                preg_match_all('/\{[^}]*\}/', $format, $m);
                foreach ($m[0] as $ph) {
                    if (! in_array($ph, UssdFlow::SMS_PLACEHOLDERS, true)) {
                        $errors["sms_channels.$i.format"] = "Channel $n: unknown placeholder $ph. Use ".implode(' ', UssdFlow::SMS_PLACEHOLDERS).'.';
                    }
                }
                if (substr_count($format, '{AMOUNT}') !== 1) {
                    $errors["sms_channels.$i.format"] = "Channel $n: the format must contain {AMOUNT} exactly once.";
                } elseif (mb_strlen(preg_replace('/[^\pL]/u', '', preg_replace('/\{[^}]*\}/', '', $format))) < 4) {
                    $errors["sms_channels.$i.format"] = "Channel $n: add the fixed words of the SMS too (e.g. “ayaad u dirtay”), not only placeholders.";
                }
                foreach (['u dirtay', 'ku shub', 'u bixisay'] as $receiptWord) {
                    if (str_contains(mb_strtolower($format), $receiptWord)) {
                        // Our own transfer receipt: as a trigger every send would start another one.
                        $errors["sms_channels.$i.format"] = "Channel $n: “{$receiptWord}” is the receipt of our own transfer — a trigger must be the money-in SMS.";
                    }
                }
            }
            $out[] = [
                'sender' => $sender,
                'format' => implode("\n", $lines),
                'currency' => in_array($c['currency'] ?? 'USD', UssdFlow::SMS_CURRENCIES, true) ? ($c['currency'] ?? 'USD') : 'USD',
            ];
        }
        if ($errors !== []) {
            throw ValidationException::withMessages($errors);
        }

        return $out;
    }

    /**
     * Shape the phone's send engine supports: one dial code first, then the PIN its popup asks
     * for, then menu answers. Only known placeholders.
     */
    private function checkSteps(array $raw): array
    {
        $steps = [];
        $errors = [];
        foreach (array_values($raw) as $i => $s) {
            $type = $s['type'];
            $value = trim((string) ($s['value'] ?? ''));
            if (isset(UssdFlow::PLACEHOLDER_STEPS[$type])) {
                // "Recipient number" / "Amount" picked from the dropdown: no typing, no typos.
                [$type, $value] = ['input', UssdFlow::PLACEHOLDER_STEPS[$type]];
            }
            if (in_array($type, ['dial', 'input'], true)) {
                // A stray space ("*113*{RECIPIENT} *{AMOUNT}#") would be dialed as-is — drop it.
                $value = preg_replace('/\s+/', '', $value);
            }
            $n = $i + 1;
            if (in_array($type, ['dial', 'input'], true) && $value === '') {
                $errors["steps.$i.value"] = "Step $n needs a value.";
            }
            if ($type === 'dial' && $i !== 0) {
                $errors["steps.$i.type"] = "Step $n: only the first step can dial a code.";
            }
            if ($type === 'dial' && $value !== '' && ! preg_match('/^\*[0-9*#{}A-Z_]*#$/', $value)) {
                $errors["steps.$i.value"] = "Step $n: a dial code starts with * and ends with # (e.g. *805*{RECIPIENT}*{AMOUNT}*{PIN2}#).";
            }
            if ($type === 'input' && $value !== '' && ! preg_match('/^[0-9.{}A-Z_]+$/', $value)) {
                $errors["steps.$i.value"] = "Step $n: type digits or a placeholder only.";
            }
            preg_match_all('/\{[^}]*\}/', $value, $m);
            foreach ($m[0] as $ph) {
                if (! in_array($ph, UssdFlow::PLACEHOLDERS, true)) {
                    $errors["steps.$i.value"] = "Step $n: unknown placeholder $ph. Use ".implode(' ', UssdFlow::PLACEHOLDERS).'.';
                }
            }
            $steps[] = [
                'type' => $type,
                'value' => in_array($type, ['dial', 'input'], true) ? $value : null,
            ];
        }
        if (($steps[0]['type'] ?? '') !== 'dial') {
            $errors['steps.0.type'] = 'Step 1 must dial the USSD code.';
        }
        $pinTypes = ['pin1', 'pin2', 'bank_pin'];
        $step2 = $steps[1] ?? ['type' => '', 'value' => ''];
        // Short flow: step 2 is the PIN the popup asks for. Long (menu) flow: step 2 is the first
        // menu number (e.g. *111# -> 1) and a PIN step comes later.
        $longMenu = $step2['type'] === 'input' && preg_match('/^[0-9]{1,3}$/', (string) $step2['value'])
            && collect($steps)->contains(fn ($s) => in_array($s['type'], $pinTypes, true));
        if (! in_array($step2['type'], $pinTypes, true) && ! $longMenu) {
            $errors['steps.1.type'] = 'Step 2 must be the PIN the popup asks for, or the first menu number (e.g. 1) of a long flow with a PIN step later.';
        }
        $all = collect($steps);
        $admin = $all->contains(fn ($s) => $s['type'] === 'pin2' || str_contains((string) $s['value'], '{PIN2}'));
        $bank = $all->contains(fn ($s) => $s['type'] === 'bank_pin' || str_contains((string) $s['value'], '{BANK_PIN}'));
        if ($admin && $bank) {
            // The phone keeps one second PIN per transfer: the flow's Admin PIN or the saved Bank PIN.
            $errors['steps'] = 'Use Admin PIN or Bank PIN in one flow, not both.';
        }
        $usesAmount = collect($steps)->contains(fn ($s) => str_contains((string) $s['value'], '{AMOUNT}'));
        if (! $usesAmount) {
            $errors['steps'] = 'One step must contain {AMOUNT}.';
        }
        if ($errors !== []) {
            throw ValidationException::withMessages($errors);
        }

        return $steps;
    }
}
