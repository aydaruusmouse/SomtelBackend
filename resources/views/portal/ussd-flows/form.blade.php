@extends('portal.layout')

@section('title', $flow->exists ? 'Edit flow' : 'New flow')

@section('content')
@php
    $steps = old('steps', $flow->steps ?? []);
    $types = \App\Models\UssdFlow::STEP_TYPES;
@endphp
<div class="page-header">
    <a href="{{ route('portal.ussd-flows.index') }}" class="cell-sub">← USSD flows</a>
    <h1>{{ $flow->exists ? 'Edit “'.$flow->name.'”' : 'New USSD flow' }}</h1>
    <p>Steps run in order on the phone. Placeholders: <span class="cell-mono">{RECIPIENT}</span> (number the
        customer enters), <span class="cell-mono">{AMOUNT}</span> (amount to send), <span class="cell-mono">{PIN}</span>
        (Service PIN — the wallet PIN saved in the app), <span class="cell-mono">{PIN2}</span> (Admin PIN — entered per flow in the app),
        <span class="cell-mono">{BANK_PIN}</span> (Bank PIN — saved in the app’s settings). A flow uses Admin PIN or Bank PIN, not both.
        Step 1 dials the code; step 2 is the PIN its popup asks for.</p>
</div>

<form method="post" action="{{ $flow->exists ? route('portal.ussd-flows.update', $flow) : route('portal.ussd-flows.store') }}" id="flow-form">
    @csrf
    @if ($errors->any())
        <div style="border:1px solid #fecaca;background:#fef2f2;color:#b91c1c;border-radius:.7rem;padding:.8rem 1rem;margin-bottom:1rem;">
            <b>Not saved — fix these first:</b>
            <ul style="margin:.4rem 0 0 1.1rem;">
                @foreach ($errors->all() as $e)<li>{{ $e }}</li>@endforeach
            </ul>
        </div>
    @endif
    @if($flow->exists)
        @method('PUT')
    @endif

    @php
        $companies = \App\Models\UssdFlow::companies();
        $company = old('company', $flow->company ?: config('ussd_flows.default_company', 'telesom'));
        $companyDefaults = collect($companies)->keys()->mapWithKeys(fn ($k) => [$k => array_merge(
            \App\Http\Controllers\Portal\UssdFlowController::companyDefaults($k),
            ['own_balance_check' => (bool) ($companies[$k]['own_balance_check'] ?? false)],
        )]);
    @endphp
    <div class="card" style="max-width:860px;">
        <ol class="wiz-tabs"></ol>
        <section class="wiz-page" data-title="Basics">
        <div class="field">
            <label for="company">Company</label>
            <select id="company" name="company" style="max-width:320px;">
                @foreach ($companies as $k => $c)
                    <option value="{{ $k }}" @selected($company === $k)>{{ $c['label'] ?? $k }}</option>
                @endforeach
            </select>
            <p class="hint">Choose first — it sets the SMS channels and the balance check this flow starts with.</p>
            @error('company')<p class="error">{{ $message }}</p>@enderror
        </div>
        <div class="form-grid form-grid--2">
            <div class="field">
                <label for="name">Name (shown in the app)</label>
                <input id="name" type="text" name="name" value="{{ old('name', $flow->name) }}" required maxlength="60" placeholder="Merchant payment">
                @error('name')<p class="error">{{ $message }}</p>@enderror
            </div>
            <div class="field">
                <label for="key">Key</label>
                @if($flow->exists)
                    <input id="key" type="text" value="{{ $flow->key }}" disabled>
                    <p class="hint">Fixed — phones remember the flow by it.</p>
                @else
                    <input id="key" type="text" name="key" value="{{ old('key') }}" required maxlength="40" placeholder="merchant" autocomplete="off">
                    <p class="hint">Lower-case, no spaces. Can’t be changed later.</p>
                @endif
                @error('key')<p class="error">{{ $message }}</p>@enderror
            </div>
        </div>
        <div class="field">
            <label for="description">Description (optional)</label>
            <input id="description" type="text" name="description" value="{{ old('description', $flow->description) }}" maxlength="255" placeholder="Pay a ZAAD merchant number">
        </div>

        </section>
        <section class="wiz-page" data-title="Transfer steps">
        <h3 style="margin:0 0 0.5rem;">Steps</h3>
        @error('steps')<p class="error">{{ $message }}</p>@enderror
        <div id="steps"></div>
        <div class="btn-row" style="margin-top:0.5rem;">
            <button type="button" class="btn btn--secondary btn--tiny" id="add-step">+ Add step</button>
            @unless($flow->exists)
                <button type="button" class="btn btn--secondary btn--tiny" id="load-merchant">Load merchant example</button>
                <button type="button" class="btn btn--secondary btn--tiny" id="load-bank">Load bank transfer example</button>
            @endunless
        </div>
        <h3 style="margin:1.75rem 0 0.25rem;">Success message</h3>
        <p class="hint" style="margin-top:0;">How the transfer’s complete message reads — on its last screen or in the SMS that comes after it.
            The app records the amount, where it went and who received it on the Activity card.
            Placeholders: <b>{AMOUNT}</b> (required), <b>{NAME}</b> receiver name, <b>{RECIPIENT}</b> merchant / phone number,
            <b>{TXN}</b> transaction ID, <b>{BALANCE}</b> balance after, {ANY} skips text.</p>
        <div class="form-grid" style="grid-template-columns:15rem 1fr;gap:.75rem;">
            <div class="field">
                <label for="destination_type">Sent to</label>
                <select id="destination_type" name="destination_type">
                    <option value="">—</option>
                    @foreach (\App\Models\UssdFlow::DESTINATION_TYPES as $k => $label)
                        <option value="{{ $k }}" @selected(old('destination_type', $flow->destination_type) === $k)>{{ $label }}</option>
                    @endforeach
                </select>
            </div>
            <div class="field">
                <label for="receipt_formats">Success message formats (one per line)</label>
                <textarea id="receipt_formats" name="receipt_formats" rows="3" class="cell-mono" style="width:100%;resize:vertical;"
                    placeholder="{AMOUNT} Dollar ayaad u dirtay: {NAME} ({RECIPIENT}) Tix:{TXN} Hadhaagaaga Cusub waa:{BALANCE}">{{ old('receipt_formats', $flow->receipt_formats) }}</textarea>
                @error('receipt_formats')<p class="error">{{ $message }}</p>@enderror
            </div>
        </div>
        <div class="field">
            <label for="receipt_test">Test with a real success message</label>
            <textarea id="receipt_test" rows="2" placeholder="0.37 Dollar ayaad u dirtay: HORSEED GENRAL STORE (723123) Tix:PP261209.0105.99961068 Hadhaagaaga Cusub waa:0"></textarea>
            <p class="hint" id="receipt_test_result"></p>
        </div>
        </section>
        <section class="wiz-page" data-title="SMS channels">
        <h3 style="margin:0 0 0.25rem;">SMS trigger channels</h3>
        <p class="hint" style="margin-top:0;">SMS mode: when an SMS from one of these senders matches its format, money came in — the phone
            sends its <b>{AMOUNT}</b> dollars (if at least the minimum below). If two channels report the same deposit (e.g. eDahab-USD and
            eDahab-SHL), the first one is sent and the other ignored. Sender = the name the phone shows. In the format, replace the
            changing parts with <b>{AMOUNT}</b> (dollars, required), {BALANCE}, {RECIPIENT}, {NAME} or {ANY}. Only USD channels send.</p>
        @php
            $channels = old('sms_channels', $flow->sms_channels ?? []);
            if (empty($channels)) { $channels = [['sender' => '', 'format' => '', 'currency' => 'USD']]; }
        @endphp
        <div id="sms-channels">
            @foreach ($channels as $i => $c)
            <div class="sms-channel field" style="border:1px solid #e5e7eb;border-radius:10px;padding:.75rem;margin-bottom:.75rem;">
                <div style="display:grid;grid-template-columns:1fr 130px auto;gap:.75rem;align-items:end;">
                    <div>
                        <label style="font-size:.85rem;">SMS comes from <span class="hint">(several: separate with commas)</span></label>
                        <input type="text" name="sms_channels[{{ $i }}][sender]" value="{{ $c['sender'] ?? '' }}" maxlength="120" placeholder="eDahab-USD, eDahab-SHL" list="sms-sender-suggestions" data-ch="sender">
                    </div>
                    <div>
                        <label style="font-size:.85rem;">Currency</label>
                        <select name="sms_channels[{{ $i }}][currency]" data-ch="currency">
                            @foreach (\App\Models\UssdFlow::SMS_CURRENCIES as $cur)
                                <option value="{{ $cur }}" @selected(($c['currency'] ?? 'USD') === $cur)>{{ $cur }}</option>
                            @endforeach
                        </select>
                    </div>
                    <button type="button" class="btn btn--danger btn--tiny" data-ch-remove title="Remove channel" style="margin-bottom:.6rem;">✕</button>
                </div>
                @error("sms_channels.$i.sender")<p class="error">{{ $message }}</p>@enderror
                <label style="font-size:.85rem;margin-top:.6rem;display:block;">Message format <span class="hint">(several: one per line — the first that matches is used)</span></label>
                <textarea class="cell-mono" name="sms_channels[{{ $i }}][format]" rows="4" maxlength="2000" placeholder="${AMOUNT} ayaad u dirtay {RECIPIENT}. Hadhaagaagu waa ${BALANCE}" data-ch="format" style="width:100%;resize:vertical;">{{ $c['format'] ?? '' }}</textarea>
                @error("sms_channels.$i.format")<p class="error">{{ $message }}</p>@enderror
            </div>
            @endforeach
        </div>
        <datalist id="sms-sender-suggestions">
            <option value="898"><option value="222"><option value="eDahab-USD"><option value="eDahab-SHL">
        </datalist>
        <div style="display:flex;gap:.5rem;flex-wrap:wrap;">
            <button type="button" class="btn btn--secondary btn--tiny" id="add-channel">+ Add channel</button>
        </div>
        <div class="field" style="margin-top:.75rem;">
            <label for="sms_test">Test with a real SMS</label>
            <textarea id="sms_test" rows="2" placeholder="Paste a trigger SMS here — shows which channel's format matches"></textarea>
            <p class="hint" id="sms_test_result"></p>
        </div>

        </section>
        <section class="wiz-page" data-title="Balance check">
        <div id="balance-section">
        <h3 style="margin:0 0 0.25rem;">Balance check</h3>
        <p class="hint" style="margin-top:0;">How the phone checks this wallet’s balance and reads the dollar figure with the first format that matches.
            The same formats are tried on the transfer’s last screen: while the balance is still at least the minimum, it sends again.
            Empty = the app’s own balance check (*800#).</p>
        @php
            $balMode = old('balance_mode', $flow->balance_mode ?: 'short');
            $balSteps = old('balance_steps', $flow->balance_steps ?: ($flow->balance_code
                ? [['type' => 'dial', 'value' => $flow->balance_code], ['type' => $flow->balance_pin ?: 'pin1', 'value' => '']]
                : [['type' => 'dial', 'value' => ''], ['type' => 'pin1', 'value' => '']]));
        @endphp
        @php $balPin = old('balance_pin', $flow->balance_pin ?: 'pin1'); @endphp
        <div class="field">
            <label>Balance check type</label>
            <div class="seg">
                <label class="seg__opt"><input type="radio" name="balance_mode" value="short" {{ $balMode === 'long' ? '' : 'checked' }}>
                    <span><b>Short</b><small>One code, e.g. *340*1#</small></span></label>
                <label class="seg__opt"><input type="radio" name="balance_mode" value="long" {{ $balMode === 'long' ? 'checked' : '' }}>
                    <span><b>Long</b><small>Menu steps, e.g. *111# → 1 → 2 → PIN</small></span></label>
            </div>
        </div>
        <div id="balance-long" class="field">
            <label>Balance steps</label>
            <input type="hidden" name="balance_code" id="balance_code" value="{{ old('balance_code', $flow->balance_code) }}">
            @error('balance_code')<p class="error">{{ $message }}</p>@enderror
            <div id="balance-steps"></div>
            <div class="step-row step-row--end">
                <div class="step-row__n" id="balance-last-n"></div>
                <div class="step-row__note">Balance screen — read the balance, then tap <b id="balance-finish">OK</b>.</div>
            </div>
            <button type="button" class="btn btn--secondary btn--tiny" id="add-balance-step">+ Add step</button>
            <p class="hint">Short: usually the code and the PIN (or the PIN inside the code, e.g. <code>*340*1*{PIN}#</code>). Long: menu numbers too.</p>
            @error('balance_steps')<p class="error">{{ $message }}</p>@enderror
        </div>
        <div class="field">
            <label for="min_transfer">Send while balance is at least ($)</label>
            <input id="min_transfer" type="number" step="0.01" min="0.01" name="min_transfer" value="{{ old('min_transfer', $flow->min_transfer) }}" placeholder="0.10" style="max-width:12rem;">
            <p class="hint">Empty = app default ($0.50).</p>
            @error('min_transfer')<p class="error">{{ $message }}</p>@enderror
        </div>
        <div class="field">
            <label for="balance_formats">Balance formats (one per line)</label>
            <textarea id="balance_formats" name="balance_formats" rows="3" class="cell-mono" style="width:100%;resize:vertical;" placeholder="Dollar: ${BALANCE}">{{ old('balance_formats', $flow->balance_formats) }}</textarea>
            <p class="hint">Put <b>{BALANCE}</b> where the dollar balance is; {ANY} skips text. Example screen: “Haadhaagagu Waa / Dollar: $0.87 / Shilling: 2,005,120” → <code>Dollar: ${BALANCE}</code>.</p>
            @error('balance_formats')<p class="error">{{ $message }}</p>@enderror
        </div>
        <div class="field">
            <label for="balance_test">Test with a real balance / last screen</label>
            <textarea id="balance_test" rows="3" placeholder="Paste the text of the balance screen here"></textarea>
            <p class="hint" id="balance_test_result"></p>
        </div>
        </div>
        <p class="hint" id="balance-builtin" style="margin-top:0;"><b>Balance check:</b> uses the app’s built-in Telesom check (*800#, sends from $0.50).</p>

        </section>
        <section class="wiz-page" data-title="Review &amp; save">
        <div class="field">
            <label>What the phone runs</label>
            <pre id="preview" class="secret-box cell-mono" style="white-space:pre-wrap;margin:0;"></pre>
        </div>

        <div class="form-grid form-grid--2" style="margin-top:1rem;">
            <div class="field">
                <label for="recipient_label">Recipient field label</label>
                <input id="recipient_label" type="text" name="recipient_label" value="{{ old('recipient_label', $flow->recipient_label) }}" maxlength="40" placeholder="Merchant number">
                <p class="hint">Shown in the app when a step uses {RECIPIENT}.</p>
            </div>
            <div class="field">
                <label for="pin2_label">Admin PIN field label</label>
                <input id="pin2_label" type="text" name="pin2_label" value="{{ old('pin2_label', $flow->pin2_label) }}" maxlength="40" placeholder="Admin PIN">
                <p class="hint">Name of the Admin PIN box in the app (when a step uses Admin PIN / {PIN2}). Bank PIN uses the app’s saved Bank PIN.</p>
            </div>
        </div>

        <h3 style="margin:1.5rem 0 0.5rem;">Confirmation</h3>
        <p class="hint" style="margin-top:0;">A transfer only counts as sent when one of these phrases shows (one per line, any case).
            Leave empty to use the app’s built-in Telesom receipt words (“u dirtay”, “ku shubtey” …). If nothing matches,
            the transfer is marked “not confirmed” and never re-sent.</p>
        <div class="form-grid form-grid--2">
            <div class="field">
                <label for="success_words">Success screen words</label>
                <textarea id="success_words" name="success_words" rows="3" placeholder="ayaad u dirtay">{{ old('success_words', $flow->success_words) }}</textarea>
            </div>
            <div class="field">
                <label for="sms_words">Receipt SMS words (if no format below)</label>
                <textarea id="sms_words" name="sms_words" rows="3" placeholder="ayaad u dirtay">{{ old('sms_words', $flow->sms_words) }}</textarea>
                @error('sms_words')<p class="error">{{ $message }}</p>@enderror
            </div>
        </div>

        <div class="field">
            <label for="failure_words">Failure screen words (optional)</label>
            <textarea id="failure_words" name="failure_words" rows="2" placeholder="lama helin">{{ old('failure_words', $flow->failure_words) }}</textarea>
            <p class="hint">Telesom’s reply when the payment is refused (e.g. wrong merchant). Nothing was sent; the app retries later.</p>
        </div>

        <div class="form-grid form-grid--2">
            <div class="field">
                <label for="sort_order">Order in the app’s list</label>
                <input id="sort_order" type="number" name="sort_order" value="{{ old('sort_order', $flow->sort_order ?? 0) }}" min="0" max="999">
            </div>
            <div class="field" style="align-self:end;">
                <input type="hidden" name="is_active" value="0">
                <label class="check"><input type="checkbox" name="is_active" value="1" @checked(old('is_active', $flow->is_active))> On (phones can use it)</label>
            </div>
        </div>

        </section>
        <div class="wiz-nav">
            <button type="button" class="btn btn--secondary" data-wiz="-1">← Previous</button>
            <a href="{{ route('portal.ussd-flows.index') }}" class="btn btn--secondary" style="margin-right:auto;">Cancel</a>
            <button type="button" class="btn btn--primary" data-wiz="1">Next →</button>
            <button type="submit" class="btn btn--primary" id="wiz-save">{{ $flow->exists ? 'Save changes' : 'Create flow' }}</button>
        </div>
    </div>
</form>

<style>
    .wiz-tabs { display:flex; gap:.4rem; list-style:none; padding:0; margin:0 0 1.25rem; flex-wrap:wrap; counter-reset:wz; }
    .wiz-tabs li { flex:1; min-width:7.5rem; padding:.55rem .7rem; border-radius:.6rem; background:#f1f5f9; color:#64748b; font-size:.85rem; cursor:pointer; border:1px solid transparent; }
    .wiz-tabs li b { display:block; font-size:.72rem; letter-spacing:.04em; text-transform:uppercase; opacity:.8; }
    .wiz-tabs li.is-on { background:#f0f9ff; color:#0369a1; border-color:#0ea5e9; }
    .wiz-tabs li.is-done { color:#0f172a; }
    .wiz-tabs li.has-err { border-color:#f87171; color:#b91c1c; }
    .wiz-page { display:none; min-height:22rem; }
    .wiz-page.is-on { display:block; }
    .wiz-nav { display:flex; gap:.6rem; align-items:center; margin-top:1.5rem; padding-top:1rem; border-top:1px solid #e2e8f0; }
    .step-row { display:grid; grid-template-columns:2.2rem 15rem 1fr auto; gap:.5rem; align-items:start; margin-bottom:.5rem; }
    .step-row .field { margin:0; }
    .step-row__n { padding-top:.7rem; font-family:ui-monospace,monospace; color:#64748b; }
    .step-row--end { grid-template-columns:2.2rem 1fr; }
    .step-row__note { padding:.65rem .9rem; border:1px dashed #cbd5e1; border-radius:.6rem; color:#475569; background:#f8fafc; font-size:.9rem; }
    .seg { display:flex; gap:.75rem; flex-wrap:wrap; }
    .seg__opt { display:flex; gap:.6rem; align-items:flex-start; padding:.7rem 1rem; border:1px solid #e2e8f0; border-radius:.7rem; cursor:pointer; font-weight:normal; min-width:16rem; }
    .seg__opt:has(input:checked) { border-color:#0ea5e9; background:#f0f9ff; }
    .seg__opt small { display:block; color:#64748b; font-size:.82rem; }
</style>
<script>
(function () {
    var types = @json($types);
    var placeholderSteps = @json(\App\Models\UssdFlow::PLACEHOLDER_STEPS);
    // A saved "{RECIPIENT}" / "{AMOUNT}" input shows as its own dropdown choice.
    var initial = @json(array_values($steps)).map(function (s) {
        Object.keys(placeholderSteps).forEach(function (k) {
            if (s.type === 'input' && (s.value || '').trim() === placeholderSteps[k]) { s = { type: k, value: '' }; }
        });
        return s;
    });
    var errors = @json(collect($errors->getMessages())->filter(fn ($v, $k) => str_starts_with($k, 'steps.'))->map(fn ($v) => $v[0]));
    var box = document.getElementById('steps');
    var preview = document.getElementById('preview');
    if (!box || box.dataset.ready) return;
    box.dataset.ready = '1';

    function needsValue(t) { return t === 'dial' || t === 'input'; }
    function line(t, v) {
        if (t === 'pin1') return '{PIN}';
        if (t === 'pin2') return '{PIN2}';
        if (t === 'bank_pin') return '{BANK_PIN}';
        if (t === 'confirm') return '1';
        if (placeholderSteps[t]) return placeholderSteps[t];
        return v || '…';
    }

    function render(steps) {
        box.innerHTML = '';
        steps.forEach(function (s, i) {
            var row = document.createElement('div');
            row.className = 'form-grid';
            row.style.cssText = 'grid-template-columns:2.2rem 15rem 1fr auto;align-items:start;gap:0.5rem;margin-bottom:0.5rem;';
            var opts = Object.keys(types).map(function (k) {
                return '<option value="' + k + '"' + (k === s.type ? ' selected' : '') + '>' + types[k] + '</option>';
            }).join('');
            var err = errors['steps.' + i + '.value'] || errors['steps.' + i + '.type'] || '';
            row.innerHTML =
                '<div class="cell-mono" style="padding-top:0.7rem;">' + (i + 1) + '.</div>' +
                '<div class="field" style="margin:0;"><select name="steps[' + i + '][type]">' + opts + '</select></div>' +
                '<div class="field" style="margin:0;"><input type="text" name="steps[' + i + '][value]" maxlength="120" ' +
                    'placeholder="' + (s.type === 'dial' ? '*805*{RECIPIENT}*{AMOUNT}*{PIN2}#' : '1') + '" ' +
                    (needsValue(s.type) ? '' : 'disabled style="opacity:.45" ') + '>' +
                    (err ? '<p class="error">' + err + '</p>' : '') + '</div>' +
                '<div class="btn-row" style="margin:0;padding-top:0.25rem;">' +
                    '<button type="button" class="btn btn--secondary btn--tiny" data-move="-1" title="Move up">↑</button>' +
                    '<button type="button" class="btn btn--secondary btn--tiny" data-move="1" title="Move down">↓</button>' +
                    '<button type="button" class="btn btn--danger btn--tiny" data-remove title="Remove">✕</button>' +
                '</div>';
            row.querySelector('input').value = placeholderSteps[s.type] || s.value || '';
            row.querySelector('select').addEventListener('change', function (e) {
                steps[i].type = e.target.value;
                render(steps);
            });
            row.querySelector('input').addEventListener('input', function (e) {
                steps[i].value = e.target.value;
                updatePreview(steps);
            });
            row.querySelectorAll('[data-move]').forEach(function (b) {
                b.addEventListener('click', function () {
                    var j = i + parseInt(b.dataset.move, 10);
                    if (j < 0 || j >= steps.length) return;
                    var t = steps[i]; steps[i] = steps[j]; steps[j] = t;
                    errors = {};
                    render(steps);
                });
            });
            row.querySelector('[data-remove]').addEventListener('click', function () {
                if (steps.length <= 1) return;
                steps.splice(i, 1);
                errors = {};
                render(steps);
            });
            box.appendChild(row);
        });
        updatePreview(steps);
    }

    function updatePreview(steps) {
        preview.textContent = steps.map(function (s, i) { return (i + 1) + '. ' + line(s.type, s.value); }).join('\n');
    }

    var steps = initial.length ? initial : [{ type: 'dial', value: '' }, { type: 'pin1', value: '' }];
    render(steps);

    document.getElementById('add-step').addEventListener('click', function () {
        steps.push({ type: 'input', value: '' });
        render(steps);
    });
    var merchant = document.getElementById('load-merchant');
    if (merchant) {
        merchant.addEventListener('click', function () {
            steps = [
                { type: 'dial', value: '*805*{RECIPIENT}*{AMOUNT}*{PIN2}#' },
                { type: 'pin1', value: '' }
            ];
            document.getElementById('name').value = 'Merchant payment';
            document.getElementById('key').value = 'merchant';
            document.getElementById('recipient_label').value = 'Merchant number';
            document.getElementById('pin2_label').value = 'Admin PIN';
            errors = {};
            render(steps);
        });
    }
    // The app's built-in bank transfer, as a starting point for a bank whose menu differs a little.
    var bank = document.getElementById('load-bank');
    if (bank) {
        bank.addEventListener('click', function () {
            steps = [
                { type: 'dial', value: '*800#' },
                { type: 'pin1', value: '' },
                { type: 'input', value: '5' },
                { type: 'input', value: '2' },
                { type: 'input', value: '{AMOUNT}' },
                { type: 'confirm', value: '' },
                { type: 'input', value: '{BANK_PIN}' },
                { type: 'confirm', value: '' }
            ];
            document.getElementById('name').value = 'Bank transfer';
            document.getElementById('key').value = 'bank-transfer';
            document.getElementById('recipient_label').value = '';
            document.getElementById('pin2_label').value = '';
            errors = {};
            render(steps);
        });
    }

    // SMS channels — same template → pattern rules as the app (UssdFlow.compileSmsFormat).
    var chBox = document.getElementById('sms-channels');
    function renumberChannels() {
        chBox.querySelectorAll('.sms-channel').forEach(function (row, i) {
            row.querySelectorAll('[data-ch]').forEach(function (el) {
                el.name = 'sms_channels[' + i + '][' + el.dataset.ch + ']';
            });
        });
    }
    function addChannel(sender, format, currency) {
        var first = chBox.querySelector('.sms-channel');
        var row = first.cloneNode(true);
        row.querySelectorAll('.error').forEach(function (e) { e.remove(); });
        row.querySelector('[data-ch=sender]').value = sender || '';
        row.querySelector('[data-ch=format]').value = format || '';
        row.querySelector('[data-ch=currency]').value = currency || 'USD';
        // Reuse an untouched first row instead of leaving it empty.
        var f = first.querySelector('[data-ch=sender]').value || first.querySelector('[data-ch=format]').value;
        if (!f && chBox.children.length === 1 && sender) { chBox.replaceChild(row, first); } else { chBox.appendChild(row); }
        renumberChannels();
        return row;
    }
    chBox.addEventListener('click', function (e) {
        if (!e.target.matches('[data-ch-remove]')) return;
        var row = e.target.closest('.sms-channel');
        if (chBox.children.length === 1) {
            row.querySelectorAll('input, textarea').forEach(function (i) { i.value = ''; });
        } else { row.remove(); }
        renumberChannels(); runTest();
    });
    document.getElementById('add-channel').addEventListener('click', function () {
        addChannel('', '', 'USD').querySelector('[data-ch=sender]').focus();
    });
    function compileSmsFormat(tpl, need) {
        if (tpl.indexOf(need || '{AMOUNT}') < 0) return null;
        var parts = tpl.replace(/\u00a0/g, ' ').split(/(\{[A-Z]+\})/);
        var tokens = [], groups = [];
        parts.forEach(function (p) {
            if (p === '{AMOUNT}' || p === '{BALANCE}') { tokens.push('(\\d[\\d,]*(?:\\.\\d+)?)'); groups.push(p); }
            else if (p === '{RECIPIENT}' || p === '{NAME}') { tokens.push('(.+?)'); groups.push(p); }
            else if (p === '{TXN}') { tokens.push('([A-Za-z0-9][A-Za-z0-9.\-]*)'); groups.push(p); }
            else if (p === '{ANY}') tokens.push('.*?');
            else p.split(/\s+/).forEach(function (w) {
                if (w) tokens.push(w.replace(/[.*+?^${}()|[\]\\\/-]/g, '\\$&'));
            });
        });
        try { return { re: new RegExp(tokens.join('\\s*'), 'is'), groups: groups }; } catch (e) { return null; }
    }
    // Success message tester.
    var rFmt = document.getElementById('receipt_formats'), rTest = document.getElementById('receipt_test'),
        rOut = document.getElementById('receipt_test_result');
    function runReceiptTest() {
        var msg = rTest.value.trim().replace(/\u00a0/g, ' ');
        if (!msg) { rOut.textContent = ''; return; }
        var lines = rFmt.value.split(/\r?\n/).map(function (l) { return l.trim(); }).filter(Boolean);
        for (var i = 0; i < lines.length; i++) {
            var c = compileSmsFormat(lines[i]), m = c && c.re.exec(msg);
            if (m) {
                rOut.style.color = '#16a34a';
                rOut.textContent = '✓ Line ' + (i + 1) + ': ' + c.groups.map(function (g, k) {
                    return g.replace(/[{}]/g, '') + ' = ' + (m[k + 1] || '').trim();
                }).join(' · ');
                return;
            }
        }
        rOut.style.color = '#dc2626';
        rOut.textContent = lines.length ? '✗ No format matches this message.' : 'Write a format first.';
    }
    [rFmt, rTest].forEach(function (el) { el.addEventListener('input', runReceiptTest); });
    var test = document.getElementById('sms_test'), out = document.getElementById('sms_test_result');
    function runTest() {
        var sms = test.value.trim().replace(/\u00a0/g, ' ');
        if (!sms) { out.textContent = ''; return; }
        var hits = [], any = false;
        chBox.querySelectorAll('.sms-channel').forEach(function (row) {
            var fmt = row.querySelector('[data-ch=format]').value.trim();
            if (!fmt) return;
            any = true;
            var c = null, m = null;
            fmt.split(/\r?\n/).some(function (line) {
                line = line.trim();
                c = line && compileSmsFormat(line); m = c && c.re.exec(sms);
                return !!m;
            });
            if (m) {
                var info = c.groups.map(function (g, i) { return g.replace(/[{}]/g, '') + ' = ' + m[i + 1]; }).join(', ');
                hits.push((row.querySelector('[data-ch=sender]').value || '?') + ' (' + row.querySelector('[data-ch=currency]').value + '): ' + info);
            }
        });
        if (!any) { out.style.color = ''; out.textContent = 'Write a message format first.'; return; }
        if (!hits.length) { out.style.color = '#dc2626'; out.textContent = '✗ No channel format matches — the phone would ignore this SMS.'; return; }
        out.style.color = '#16a34a';
        out.textContent = '✓ Matches ' + hits.join(' · ') + ' (the SMS must also come from that sender).';
    }
    chBox.addEventListener('input', runTest);
    chBox.addEventListener('change', runTest);
    test.addEventListener('input', runTest);
    var balFmt = document.getElementById('balance_formats'), balTest = document.getElementById('balance_test'),
        balOut = document.getElementById('balance_test_result'), balMin = document.getElementById('min_transfer');
    function runBalanceTest() {
        var screen = balTest.value.trim().replace(/\u00a0/g, ' ');
        if (!screen) { balOut.textContent = ''; return; }
        var lines = balFmt.value.split(/\r?\n/).map(function (l) { return l.trim(); }).filter(Boolean);
        if (!lines.length) { balOut.style.color = ''; balOut.textContent = 'Write a balance format first.'; return; }
        for (var i = 0; i < lines.length; i++) {
            var c = compileSmsFormat(lines[i], '{BALANCE}'), m = c && c.re.exec(screen);
            if (m) {
                var bal = parseFloat(m[1].replace(/,/g, '')), min = parseFloat(balMin.value || '0.5');
                balOut.style.color = '#16a34a';
                balOut.textContent = '✓ Line ' + (i + 1) + ' reads balance = $' + m[1] + (bal >= min ? ' → would send' : ' → below $' + min + ', no send');
                return;
            }
        }
        balOut.style.color = '#dc2626';
        balOut.textContent = '✗ No format matches — the phone could not read a balance from this screen.';
    }
    [balFmt, balTest, balMin].forEach(function (el) { el.addEventListener('input', runBalanceTest); });

    // Balance check: short (one code) or long (menu steps).
    var balSteps = @json(array_values($balSteps));
    var balTypes = @json(\App\Models\UssdFlow::BALANCE_STEP_TYPES);
    var bsBox = document.getElementById('balance-steps');
    function renderBalanceSteps() {
        bsBox.innerHTML = '';
        balSteps.forEach(function (st, i) {
            var row = document.createElement('div');
            row.className = 'step-row';
            var opts = Object.keys(balTypes).map(function (k) {
                return '<option value="' + k + '"' + (st.type === k ? ' selected' : '') + '>' + balTypes[k] + '</option>';
            }).join('');
            var typed = st.type === 'dial' || st.type === 'input';
            row.innerHTML = '<div class="step-row__n">' + (i + 1) + '.</div>' +
                '<div class="field"><select name="balance_steps[' + i + '][type]">' + opts + '</select></div>' +
                '<div class="field"><input type="text" name="balance_steps[' + i + '][value]" maxlength="60" class="cell-mono" ' +
                    'placeholder="' + (st.type === 'dial' ? '*111#' : (typed ? '1' : 'Typed automatically from the app')) + '"' +
                    (typed ? '' : ' disabled style="opacity:.55"') + '></div>' +
                '<div class="btn-row" style="margin:0;padding-top:0.25rem;">' +
                    '<button type="button" class="btn btn--secondary btn--tiny" data-move="-1" title="Move up">↑</button>' +
                    '<button type="button" class="btn btn--secondary btn--tiny" data-move="1" title="Move down">↓</button>' +
                    '<button type="button" class="btn btn--danger btn--tiny" data-remove title="Remove">✕</button></div>';
            var inp = row.querySelector('input');
            inp.value = typed ? (st.value || '') : '';
            inp.addEventListener('input', function () { balSteps[i].value = inp.value; });
            row.querySelector('select').addEventListener('change', function (e) { balSteps[i].type = e.target.value; renderBalanceSteps(); });
            row.querySelector('[data-remove]').addEventListener('click', function () { balSteps.splice(i, 1); renderBalanceSteps(); });
            row.querySelectorAll('[data-move]').forEach(function (btn) {
                btn.addEventListener('click', function () {
                    var j = i + parseInt(btn.dataset.move, 10);
                    if (j < 0 || j >= balSteps.length) return;
                    var t = balSteps[i]; balSteps[i] = balSteps[j]; balSteps[j] = t; renderBalanceSteps();
                });
            });
            bsBox.appendChild(row);
        });
        document.getElementById('balance-last-n').textContent = (balSteps.length + 1) + '.';
    }
    document.getElementById('add-balance-step').addEventListener('click', function () {
        balSteps.push({ type: 'input', value: '' }); renderBalanceSteps();
    });
    var balCodeEl = document.getElementById('balance_code');
    function applyBalanceMode() {
        var long = document.querySelector('input[name=balance_mode]:checked').value === 'long';
        document.getElementById('balance-finish').textContent = long ? 'OK' : 'Cancel';
    }
    // Picking Short or Long fills in that company's default steps (still editable).
    document.querySelectorAll('input[name=balance_mode]').forEach(function (r) {
        r.addEventListener('change', function () {
            var preset = ((companyDefaults[companySel.value] || {}).balance_presets || {})[r.value];
            if (preset && preset.length) {
                balSteps = JSON.parse(JSON.stringify(preset));
                renderBalanceSteps();
            }
            applyBalanceMode();
        });
    });
    balCodeEl.addEventListener('input', applyBalanceMode);
    renderBalanceSteps(); applyBalanceMode();
    // Company: Somtel brings its own balance check; Telesom uses the app's built-in one.
    var companyDefaults = @json($companyDefaults);
    var companySel = document.getElementById('company');
    var isNewFlow = {{ $flow->exists ? 'false' : 'true' }};
    function applyCompanyVisibility() {
        var own = (companyDefaults[companySel.value] || {}).own_balance_check;
        document.getElementById('balance-section').style.display = own ? '' : 'none';
        document.getElementById('balance-builtin').style.display = own ? 'none' : '';
    }
    function fillCompanyDefaults() {
        var d = companyDefaults[companySel.value] || {};
        var rows = chBox.querySelectorAll('.sms-channel');
        for (var i = rows.length - 1; i > 0; i--) rows[i].remove();
        var first = chBox.querySelector('.sms-channel');
        first.querySelectorAll('input, textarea').forEach(function (el) { el.value = ''; });
        first.querySelector('[data-ch=currency]').value = 'USD';
        (d.sms_channels || []).forEach(function (c, i) {
            if (i === 0) {
                first.querySelector('[data-ch=sender]').value = c.sender;
                first.querySelector('[data-ch=format]').value = c.format;
                first.querySelector('[data-ch=currency]').value = c.currency || 'USD';
            } else { addChannel(c.sender, c.format, c.currency); }
        });
        renumberChannels();
        document.getElementById('balance_code').value = d.balance_code || '';
        document.querySelector('input[name=balance_mode][value=' + (d.balance_mode === 'long' ? 'long' : 'short') + ']').checked = true;
        balSteps = d.balance_steps || (d.balance_code ? [{ type: 'dial', value: d.balance_code }, { type: 'pin1', value: '' }]
            : [{ type: 'dial', value: '' }, { type: 'pin1', value: '' }]);
        renderBalanceSteps(); applyBalanceMode();
        document.getElementById('balance_formats').value = d.balance_formats || '';
        document.getElementById('min_transfer').value = d.min_transfer || '';
        runTest(); runBalanceTest();
    }
    companySel.addEventListener('change', function () {
        // A new flow starts from the company's defaults; an existing one keeps what was saved.
        if (isNewFlow || confirm('Replace this flow’s SMS channels and balance check with the ' +
            companySel.options[companySel.selectedIndex].text + ' defaults?')) {
            fillCompanyDefaults();
        }
        applyCompanyVisibility();
    });
    applyCompanyVisibility();
})();
// Wizard: one section at a time; Save on the last. Opens on the first section with an error.
(function () {
    var pages = [].slice.call(document.querySelectorAll('.wiz-page'));
    var tabs = document.querySelector('.wiz-tabs');
    if (!pages.length || !tabs) return;
    // Order for every flow: Basics, Balance check, SMS channels, Transfer steps, Review & save.
    var order = ['Basics', 'Balance check', 'SMS channels', 'Transfer steps', 'Review & save'];
    pages.sort(function (a, b) { return order.indexOf(a.dataset.title) - order.indexOf(b.dataset.title); });
    var anchor = pages[0].parentNode.querySelector('.wiz-nav');
    pages.forEach(function (p) { anchor.parentNode.insertBefore(p, anchor); });
    var prev = document.querySelector('[data-wiz="-1"]'), next = document.querySelector('[data-wiz="1"]'), save = document.getElementById('wiz-save');
    pages.forEach(function (p, i) {
        var li = document.createElement('li');
        li.innerHTML = '<b>Step ' + (i + 1) + '</b>' + p.dataset.title;
        if (p.querySelector('.error')) li.classList.add('has-err');
        li.addEventListener('click', function () { show(i); });
        tabs.appendChild(li);
    });
    var cur = 0;
    function show(i) {
        cur = Math.max(0, Math.min(pages.length - 1, i));
        pages.forEach(function (p, k) {
            p.classList.toggle('is-on', k === cur);
            tabs.children[k].classList.toggle('is-on', k === cur);
            tabs.children[k].classList.toggle('is-done', k < cur);
        });
        prev.style.visibility = cur === 0 ? 'hidden' : '';
        next.style.display = cur === pages.length - 1 ? 'none' : '';
        save.style.display = cur === pages.length - 1 ? '' : 'none';
        tabs.scrollIntoView({ block: 'nearest' });
    }
    prev.addEventListener('click', function () { show(cur - 1); });
    next.addEventListener('click', function () { show(cur + 1); });
    var firstErr = pages.findIndex(function (p) { return p.querySelector('.error'); });
    show(firstErr >= 0 ? firstErr : 0);
})();
</script>
@endsection
