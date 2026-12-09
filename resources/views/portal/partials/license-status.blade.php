@php
    $license = $account->primaryLicense();
@endphp
@if($license === null)
    <span class="badge badge--muted">No license</span>
@elseif($license->isRevoked())
    <span class="badge" style="background:var(--danger-bg);color:#b91c1c;">Revoked</span>
@elseif($license->isExpired())
    <span class="badge" style="background:#fff7ed;color:#c2410c;">Expired</span>
@else
    <span class="badge badge--ok">Active</span>
@endif
