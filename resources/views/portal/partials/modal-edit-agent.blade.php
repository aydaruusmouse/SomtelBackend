@php
    $open = session('open_edit') === 'agent';
    $editId = session('edit_agent_id');
    $formAction = $editId ? route('portal.agents.update', $editId) : '#';
@endphp
<div id="modal-edit-agent" class="modal-backdrop{{ $open ? ' is-open' : '' }}" role="dialog" aria-modal="true" aria-labelledby="modal-edit-agent-title">
    <div class="modal-card">
        <div class="modal-head">
            <div>
                <h2 id="modal-edit-agent-title">Edit agent</h2>
                <p>Update name, phone, email, exchange commission, and portal password. Mark code stays the same.</p>
            </div>
            <button type="button" class="modal-close" data-close-modal aria-label="Close">&times;</button>
        </div>
        <form id="form-edit-agent" method="post" action="{{ $formAction }}" data-turbo="false">
            @csrf
            @method('PUT')
            <div class="field">
                <label for="edit_agent_name">Full name</label>
                <input id="edit_agent_name" type="text" name="name" data-edit-field="name" value="{{ old('name') }}" required autocomplete="name">
                @error('name')
                    <p class="error">{{ $message }}</p>
                @enderror
            </div>
            <div class="form-grid form-grid--2">
                <div class="field">
                    <label for="edit_agent_phone">Phone number</label>
                    <input id="edit_agent_phone" type="text" name="phone" data-edit-field="phone" value="{{ old('phone') }}" required autocomplete="off">
                    @error('phone')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
                <div class="field">
                    <label for="edit_agent_email">Portal email</label>
                    <input id="edit_agent_email" type="email" name="email" data-edit-field="email" value="{{ old('email') }}" required autocomplete="username">
                    @error('email')
                        <p class="error">{{ $message }}</p>
                    @enderror
                </div>
            </div>
            <div class="field">
                <label for="edit_agent_exchange_commission">Exchange commission (%)</label>
                <input id="edit_agent_exchange_commission" type="number" name="exchange_commission" data-edit-field="exchange_commission"
                    value="{{ old('exchange_commission') }}" required min="0" max="100" step="0.01" inputmode="decimal" placeholder="e.g. 2.50">
                <p class="hint">Percent taken as exchange commission for this agent (0–100).</p>
                @error('exchange_commission')
                    <p class="error">{{ $message }}</p>
                @enderror
            </div>
            <div class="field">
                <label for="edit_agent_password">Portal password</label>
                <input id="edit_agent_password" type="text" name="password" autocomplete="new-password" placeholder="Leave blank to keep current">
                <p class="hint">Only fill this to set a new portal password.</p>
            </div>
            <div class="btn-row" style="margin-top:1.25rem;">
                <button type="submit" class="btn btn--primary">Save changes</button>
                <button type="button" class="btn btn--secondary" data-close-modal>Cancel</button>
            </div>
        </form>
    </div>
</div>
