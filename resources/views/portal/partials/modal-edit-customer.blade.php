@php
    $updateRoute = $updateRoute ?? 'portal.customers.update';
    $includeAgent = $includeAgent ?? false;
    $agents = $agents ?? collect();
    $open = session('open_edit') === 'customer';
    $editId = session('edit_customer_id');
    $formAction = $editId ? route($updateRoute, $editId) : '#';
@endphp
<div id="modal-edit-customer" class="modal-backdrop{{ $open ? ' is-open' : '' }}" role="dialog" aria-modal="true" aria-labelledby="modal-edit-customer-title">
    <div class="modal-card">
        <div class="modal-head">
            <div>
                <h2 id="modal-edit-customer-title">Edit customer</h2>
                <p>Update username, exchange number, phone, and password. License key is unchanged.</p>
            </div>
            <button type="button" class="modal-close" data-close-modal aria-label="Close">&times;</button>
        </div>
        <form id="form-edit-customer" method="post" action="{{ $formAction }}" data-turbo="false">
            @csrf
            @method('PUT')
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="edit_username">Username</label>
                    <input id="edit_username" type="text" name="username" data-edit-field="username" value="{{ old('username') }}" required minlength="3" maxlength="64" autocomplete="off">
                    @error('username')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
                <div class="field">
                    <label for="edit_exchange_number">Exchange number</label>
                    <input id="edit_exchange_number" type="text" name="exchange_number" data-edit-field="exchange_number" value="{{ old('exchange_number') }}" required minlength="2" maxlength="64" autocomplete="off">
                    @error('exchange_number')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
            </div>
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="edit_phone">Phone number</label>
                    <input id="edit_phone" type="text" name="phone" data-edit-field="phone" value="{{ old('phone') }}" required autocomplete="off">
                    @error('phone')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
                <div class="field">
                    <label for="edit_password">App password</label>
                    <input id="edit_password" type="text" name="password" autocomplete="new-password" placeholder="Leave blank to keep current">
                    <p class="hint">Only fill this to set a new app password.</p>
                </div>
            </div>
            @if($includeAgent)
            <div class="field">
                <label for="edit_agent_id">Agent mark</label>
                <select id="edit_agent_id" name="agent_id" data-edit-field="agent_id">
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
                <button type="submit" class="btn btn--primary">Save changes</button>
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
            </div>
        </form>
    </div>
</div>
