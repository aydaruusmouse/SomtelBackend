{{-- Record a payment taken by hand. Needs $plans, $allAccounts. Open with data-open-modal="modal-record-payment";
     a button with data-edit-action + data-app_account_id preselects the customer. --}}
@php $firstPlan = $plans->firstWhere('is_active', true) ?? $plans->first(); @endphp
<div id="modal-record-payment" class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card" style="max-width:600px;">
        <div class="modal-head">
            <div><h2>Record payment</h2><p>Money you took by hand (cash, ZAAD, eDahab, bank). Saved as approved.</p></div>
            <button class="modal-close" data-close-modal>&times;</button>
        </div>
        <form action="{{ route('portal.billing.record') }}" method="post" data-record-payment>
            @csrf
            <div class="form-grid form-grid--2">
                <div class="field field--full">
                    <label>Customer</label>
                    <select name="app_account_id" data-edit-field="app_account_id" required>
                        <option value="">Choose a customer…</option>
                        @foreach ($allAccounts as $a)
                            <option value="{{ $a->id }}" @selected(old('app_account_id') == $a->id)>{{ $a->username ?: $a->phone }}{{ $a->exchange_number ? ' · '.$a->exchange_number : '' }}</option>
                        @endforeach
                    </select>
                </div>
                <div class="field">
                    <label>Plan</label>
                    <select name="license_plan_id" data-rp-plan>
                        @foreach ($plans as $p)
                            <option value="{{ $p->id }}" data-days="{{ $p->days }}" data-price="{{ $p->price }}" data-currency="{{ $p->currency }}" @selected($firstPlan?->id === $p->id)>{{ $p->name }} · {{ $p->days }} days · {{ rtrim(rtrim(number_format((float) $p->price, 2), '0'), '.') }} {{ $p->currency }}</option>
                        @endforeach
                        <option value="" data-days="30" data-price="" data-currency="USD">Custom</option>
                    </select>
                </div>
                <div class="field"><label>Days</label><input type="number" name="days" min="1" max="3650" value="{{ old('days', $firstPlan?->days ?? 30) }}" data-rp-days required></div>
                <div class="field"><label>Price</label><input type="number" step="0.01" min="0" name="list_price" value="{{ old('list_price', $firstPlan?->price) }}" data-rp-price required></div>
                <div class="field"><label>Discount</label><input type="number" step="0.01" min="0" name="discount" value="{{ old('discount', 0) }}" data-rp-discount></div>
                <div class="field"><label>Amount paid</label><input type="number" step="0.01" min="0" name="amount" value="{{ old('amount', $firstPlan?->price) }}" data-rp-amount required></div>
                <div class="field"><label>Currency</label><select name="currency" data-rp-currency>@foreach (['USD', 'SLSH'] as $c)<option @selected(old('currency', $firstPlan?->currency ?? 'USD') === $c)>{{ $c }}</option>@endforeach</select></div>
                <div class="field field--full"><div class="rp-summary" data-rp-summary></div></div>
                <div class="field"><label>Paid by</label><select name="method">@foreach (\App\Models\LicensePayment::METHODS as $m)<option @selected(old('method') === $m)>{{ $m }}</option>@endforeach</select></div>
                <div class="field"><label>Payment date</label><input type="date" name="paid_at" value="{{ old('paid_at', now()->toDateString()) }}" required></div>
                <div class="field field--full"><label>Reference / from number <span style="font-weight:400;color:var(--text-secondary);">(optional)</span></label><input type="text" name="reference" maxlength="120" value="{{ old('reference') }}" placeholder="e.g. ZAAD transaction ID"></div>
                <div class="field field--full"><label>Note <span style="font-weight:400;color:var(--text-secondary);">(optional)</span></label><input type="text" name="note" maxlength="255" value="{{ old('note') }}" placeholder="e.g. paid at the office"></div>
                <label class="check field--full"><input type="checkbox" name="extend" value="1" @checked(old('extend', true)) data-rp-extend> <span>Extend license by <strong data-rp-days-label>{{ $firstPlan?->days ?? 30 }}</strong> days</span></label>
            </div>
            @if ($errors->any())
                <div class="rp-errors">{{ $errors->first() }}</div>
            @endif
            <div class="modal-foot">
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
                <button class="btn btn--primary">Save payment</button>
            </div>
        </form>
    </div>
</div>
<style>
    .rp-summary { padding:.6rem .8rem; border-radius:10px; background:var(--surface-2, #F4F7FB); font-size:.85rem; }
    .rp-summary.is-partial { background:var(--warning-bg, #fffbeb); color:var(--warning, #b45309); }
    .rp-summary.is-full { background:var(--success-bg, #ecfdf5); color:#047857; }
    .rp-errors { margin:.75rem 0 0; padding:.6rem .8rem; border-radius:10px; background:var(--danger-bg, #fef2f2); color:#b91c1c; font-size:.85rem; }
</style>
<script>
(function () {
    function setup(form) {
        if (!form || form.dataset.rpReady) return;
        form.dataset.rpReady = '1';
        var q = function (s) { return form.querySelector(s); };
        var plan = q('[data-rp-plan]'), days = q('[data-rp-days]'), price = q('[data-rp-price]'),
            disc = q('[data-rp-discount]'), amt = q('[data-rp-amount]'), cur = q('[data-rp-currency]'),
            sum = q('[data-rp-summary]'), dl = q('[data-rp-days-label]'), amtTouched = false;
        function num(el) { var v = parseFloat(el.value); return isNaN(v) ? 0 : v; }
        function due() { return Math.max(0, Math.round((num(price) - num(disc)) * 100) / 100); }
        function refresh() {
            if (!amtTouched) amt.value = due().toFixed(2);
            var d = due(), paid = num(amt), left = Math.round((d - paid) * 100) / 100, c = cur.value;
            dl.textContent = days.value || '0';
            sum.classList.remove('is-partial', 'is-full');
            if (left > 0) {
                sum.classList.add('is-partial');
                sum.textContent = 'Due ' + d.toFixed(2) + ' ' + c + ' · paid ' + paid.toFixed(2) + ' → partial, ' + left.toFixed(2) + ' ' + c + ' still due';
            } else {
                sum.classList.add('is-full');
                sum.textContent = 'Due ' + d.toFixed(2) + ' ' + c + (num(disc) > 0 ? ' (after ' + num(disc).toFixed(2) + ' discount)' : '') + ' · paid in full';
            }
        }
        plan.addEventListener('change', function () {
            var o = plan.options[plan.selectedIndex];
            if (o.dataset.days) days.value = o.dataset.days;
            if (o.dataset.price !== '') price.value = o.dataset.price;
            if (o.dataset.currency) cur.value = o.dataset.currency;
            amtTouched = false; refresh();
        });
        [days, price, disc, cur].forEach(function (el) { el.addEventListener('input', refresh); el.addEventListener('change', refresh); });
        amt.addEventListener('input', function () { amtTouched = true; refresh(); });
        refresh();
    }
    function init() { document.querySelectorAll('form[data-record-payment]').forEach(setup); }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init); else init();
    document.addEventListener('turbo:load', init);
})();
</script>
@if ($errors->any() && old('app_account_id'))
    <script>document.addEventListener('DOMContentLoaded', function () { var m = document.getElementById('modal-record-payment'); if (m && window.openModal) window.openModal('modal-record-payment'); });</script>
@endif
