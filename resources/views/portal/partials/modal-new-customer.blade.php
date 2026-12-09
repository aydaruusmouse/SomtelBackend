@php
    $action = $action ?? route('portal.customers.store');
    $includeAgent = $includeAgent ?? false;
    $agents = $agents ?? collect();
    $editing = session('open_edit') === 'customer';
    $open = ! $editing && ($errors->any() || request()->boolean('new'));
@endphp
<div id="modal-new-customer" class="modal-backdrop{{ $open ? ' is-open' : '' }}" role="dialog" aria-modal="true" aria-labelledby="modal-new-customer-title">
    <div class="modal-card">
        <div class="modal-head">
            <div>
                <h2 id="modal-new-customer-title">New customer</h2>
                <p>Creates one app account and one license key. Copy the key from the next screen.</p>
            </div>
            <button type="button" class="modal-close" data-close-modal aria-label="Close">&times;</button>
        </div>
        <form method="post" action="{{ $action }}" data-turbo="false">
            @csrf
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="username">Username</label>
                    <input id="username" type="text" name="username" value="{{ old('username') }}" required minlength="3" maxlength="64" autocomplete="off" placeholder="e.g. ali.hassan">
                    @error('username')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
                <div class="field">
                    <label for="exchange_number">Exchange number</label>
                    <input id="exchange_number" type="text" name="exchange_number" value="{{ old('exchange_number') }}" required minlength="2" maxlength="64" autocomplete="off" placeholder="e.g. EX-1024">
                    @error('exchange_number')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
            </div>
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="phone">Phone number</label>
                    <input id="phone" type="text" name="phone" value="{{ old('phone') }}" required placeholder="252634000111" autocomplete="off">
                    <p class="hint">Digits only, same format the customer enters in the app.</p>
                    @error('phone')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
                <div class="field">
                    <label for="password">App password</label>
                    <input id="password" type="text" name="password" value="{{ old('password') }}" required autocomplete="new-password" placeholder="Min. 6 characters">
                </div>
            </div>
            <div class="field">
                <label for="label">License label <span style="font-weight:400;color:var(--text-secondary);">(optional)</span></label>
                <input id="label" type="text" name="label" value="{{ old('label') }}" placeholder="e.g. Monthly plan — Ali">
            </div>
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="max_activations">Max devices</label>
                    <input id="max_activations" type="number" name="max_activations" value="{{ old('max_activations', 1) }}" min="1" max="99" required>
                </div>
                <div class="field">
                    <label for="expires_at">Expires <span style="font-weight:400;color:var(--text-secondary);">(optional)</span></label>
                    <input id="expires_at" type="date" name="expires_at" value="{{ old('expires_at') }}">
                    <p class="hint">Leave empty for no expiry date.</p>
                </div>
            </div>
            @if($includeAgent)
            <div class="field">
                <label for="agent_id">Agent mark <span style="font-weight:400;color:var(--text-secondary);">(optional)</span></label>
                <select id="agent_id" name="agent_id">
                    <option value="">No agent — admin sale</option>
                    @foreach($agents as $agent)
                        <option value="{{ $agent->id }}" @selected((string) old('agent_id') === (string) $agent->id)>
                            {{ $agent->name }} ({{ $agent->code }}){{ empty($agent->is_active) ? ' — disabled' : '' }}
                        </option>
                    @endforeach
                </select>
            </div>
            @endif
            <div class="btn-row" style="margin-top:1.25rem;">
                <button type="submit" class="btn btn--primary">Create customer</button>
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
            </div>
        </form>
    </div>
</div>
