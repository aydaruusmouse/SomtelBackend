{{--
    License end picker: separate date + time (to the second) fields styled like the portal, plus
    quick "+1 hour / +1 day / +7 days / +30 days" chips. Submits one `expires_at` (portal time zone).
    Params: $pid (unique id), $value ('Y-m-d\TH:i:s' or null), $required (bool).
--}}
@php
    $tz = config('licensing.portal_timezone');
    $v = $value ? \Illuminate\Support\Carbon::parse($value) : null;
@endphp
<div class="xp" id="xp-{{ $pid }}" data-tz-now="{{ now($tz)->format('Y-m-d\TH:i:s') }}">
    <input type="hidden" name="expires_at" value="{{ $v?->format('Y-m-d\TH:i:s') }}" @if($required) required @endif>
    <div class="xp-row">
        <label class="xp-box">
            <span class="xp-cap">Date</span>
            <input type="date" class="xp-date" value="{{ $v?->format('Y-m-d') }}" min="{{ now($tz)->format('Y-m-d') }}"
                   oninput="xpSync('{{ $pid }}')" @if($required) required @endif>
        </label>
        <label class="xp-box">
            <span class="xp-cap">Time</span>
            <input type="time" class="xp-time" step="1" value="{{ $v?->format('H:i:s') ?? '23:59:59' }}"
                   oninput="xpSync('{{ $pid }}')">
        </label>
    </div>
    <div class="xp-chips">
        <span class="xp-from">From now:</span>
        @foreach ([['+1 hour', 3600], ['+1 day', 86400], ['+7 days', 604800], ['+30 days', 2592000]] as [$label, $secs])
            <button type="button" class="xp-chip" onclick="xpAdd('{{ $pid }}', {{ $secs }})">{{ $label }}</button>
        @endforeach
    </div>
    <p class="xp-preview" id="xp-prev-{{ $pid }}">{{ $v ? 'Ends '.$v->format('D, d M Y · H:i:s') : 'Pick a date and time' }}</p>
</div>

@once
<style>
    .xp { max-width: 26rem; }
    .xp-row { display: flex; gap: .6rem; }
    .xp-box { flex: 1; display: flex; flex-direction: column; gap: .25rem; padding: .45rem .7rem; border: 1px solid var(--border, #dfe3ea);
              border-radius: 12px; background: #fff; cursor: text; transition: border-color .15s, box-shadow .15s; }
    .xp-box:focus-within { border-color: #0ea5e9; box-shadow: 0 0 0 3px rgba(14,165,233,.15); }
    .xp-cap { font-size: .7rem; font-weight: 600; letter-spacing: .04em; text-transform: uppercase; color: var(--text-secondary, #64748b); }
    .xp-box input { border: 0; outline: 0; padding: 0; font: inherit; font-size: .98rem; font-weight: 600; color: var(--text-primary, #0f172a);
                    background: transparent; width: 100%; }
    .xp-box input::-webkit-calendar-picker-indicator { opacity: .55; cursor: pointer; }
    .xp-chips { display: flex; flex-wrap: wrap; align-items: center; gap: .4rem; margin-top: .6rem; }
    .xp-from { font-size: .78rem; color: var(--text-secondary, #64748b); margin-right: .15rem; }
    .xp-chip { border: 1px solid #cfe7f7; background: #f0f9ff; color: #0369a1; font-size: .8rem; font-weight: 600;
               padding: .3rem .7rem; border-radius: 999px; cursor: pointer; }
    .xp-chip:hover { background: #e0f2fe; }
    .xp-preview { margin: .55rem 0 0; font-size: .82rem; color: var(--text-secondary, #64748b); }
</style>
<script>
    window.xpSync = function (pid) {
        var root = document.getElementById('xp-' + pid);
        var d = root.querySelector('.xp-date').value, t = root.querySelector('.xp-time').value || '23:59:59';
        if (t.length === 5) t += ':00';
        root.querySelector('input[name=expires_at]').value = d ? d + 'T' + t : '';
        var prev = document.getElementById('xp-prev-' + pid);
        if (!d) { prev.textContent = 'Pick a date and time'; return; }
        var dt = new Date(d + 'T' + t);
        prev.textContent = 'Ends ' + dt.toLocaleDateString(undefined, { weekday: 'short', day: '2-digit', month: 'short', year: 'numeric' })
            + ' · ' + t;
    };
    window.xpAdd = function (pid, secs) {
        var root = document.getElementById('xp-' + pid);
        // "Now" in the portal time zone (server-rendered), advanced by the time the page has been open.
        var base = new Date(new Date(root.dataset.tzNow).getTime() + (Date.now() - window.__xpLoaded) + secs * 1000);
        var p = function (n) { return String(n).padStart(2, '0'); };
        root.querySelector('.xp-date').value = base.getFullYear() + '-' + p(base.getMonth() + 1) + '-' + p(base.getDate());
        root.querySelector('.xp-time').value = p(base.getHours()) + ':' + p(base.getMinutes()) + ':' + p(base.getSeconds());
        xpSync(pid);
    };
    window.__xpLoaded = window.__xpLoaded || Date.now();
</script>
@endonce
