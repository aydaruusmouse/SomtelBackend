@extends('portal.layout')

@section('title', 'Sign in')

@section('content')
<div class="guest-card">
    <div class="brand-mini">
        <div>
            <img src="{{ asset('brand/logo-light.png') }}" alt="SUGE Exchange">
            <h1>Welcome back</h1>
            <span>Admin portal</span>
        </div>
    </div>
    <p style="margin:0 0 1.25rem;color:var(--text-secondary);font-size:0.9rem;line-height:1.5;">
        Staff sign-in to manage mobile customers and license keys. This is not the Android app login.
    </p>
    <form method="post" action="{{ url('/portal/login') }}" data-turbo="false">
        @csrf
        <div class="field">
            <label for="email">Email</label>
            <input id="email" type="email" name="email" value="{{ old('email') }}" required autofocus autocomplete="username" placeholder="you@company.com">
            @error('email')
                <p class="error">{{ $message }}</p>
            @enderror
        </div>
        <div class="field">
            <label for="password">Password</label>
            <input id="password" type="password" name="password" required autocomplete="current-password" placeholder="••••••••">
        </div>
        <label class="check" style="margin-bottom:1.25rem;">
            <input type="checkbox" name="remember" value="1">
            Keep me signed in on this device
        </label>
        <button type="submit" class="btn btn--primary" style="width:100%;padding:0.8rem;">Sign in</button>
    </form>
    <p style="margin:1.25rem 0 0;text-align:center;font-size:0.85rem;color:var(--text-secondary);">
        Selling the app? <a href="{{ route('agent.login') }}">Agent sign-in</a>
    </p>
</div>
@endsection
