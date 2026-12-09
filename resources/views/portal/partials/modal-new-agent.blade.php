@php
    $editing = session('open_edit') === 'agent';
    $open = ! $editing && ($errors->any() || request()->boolean('new'));
@endphp
<div id="modal-new-agent" class="modal-backdrop{{ $open ? ' is-open' : '' }}" role="dialog" aria-modal="true" aria-labelledby="modal-new-agent-title">
    <div class="modal-card">
        <div class="modal-head">
            <div>
                <h2 id="modal-new-agent-title">New agent</h2>
                <p>Creates a portal login. Customers they register are marked to their unique code.</p>
            </div>
            <button type="button" class="modal-close" data-close-modal aria-label="Close">&times;</button>
        </div>
        <form method="post" action="{{ route('portal.agents.store') }}" data-turbo="false">
            @csrf
            <div class="field">
                <label for="name">Full name</label>
                <input id="name" type="text" name="name" value="{{ old('name') }}" required autocomplete="name" placeholder="Agent name">
                @error('name')
                    <p class="error">{{ $message }}</p>
                @enderror
            </div>
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="phone">Phone number</label>
                    <input id="phone" type="text" name="phone" value="{{ old('phone') }}" required placeholder="252634000111" autocomplete="off">
                    @error('phone')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
                <div class="field">
                    <label for="email">Portal email</label>
                    <input id="email" type="email" name="email" value="{{ old('email') }}" required autocomplete="username" placeholder="agent@example.com">
                    @error('email')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
            </div>
            <div class="field">
                <label for="exchange_commission">Exchange commission (%)</label>
                <input id="exchange_commission" type="number" name="exchange_commission"
                    value="{{ old('exchange_commission', '0') }}" min="0" max="100" step="0.01" inputmode="decimal" placeholder="e.g. 2.50">
                <p class="hint">Percent taken as exchange commission for this agent (0–100).</p>
                @error('exchange_commission')
                    <p class="error">{{ $message }}</p>
                @enderror
            </div>
            <div class="field">
                <label for="password">Portal password</label>
                <input id="password" type="text" name="password" value="{{ old('password') }}" required autocomplete="new-password" placeholder="Min. 6 characters">
                <p class="hint">They sign in at <span class="cell-mono">/agent/login</span> — not the Android app.</p>
                @error('password')
                    <p class="error">{{ $message }}</p>
                @enderror
            </div>
            <div class="btn-row" style="margin-top:1.25rem;">
                <button type="submit" class="btn btn--primary">Register agent</button>
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
            </div>
        </form>
    </div>
</div>
