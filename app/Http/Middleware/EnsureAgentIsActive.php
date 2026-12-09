<?php

namespace App\Http\Middleware;

use Closure;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\Auth;
use Symfony\Component\HttpFoundation\Response;

class EnsureAgentIsActive
{
    public function handle(Request $request, Closure $next): Response
    {
        $agent = Auth::guard('agent')->user();
        if ($agent && ! $agent->is_active) {
            Auth::guard('agent')->logout();
            $request->session()->invalidate();
            $request->session()->regenerateToken();

            return redirect()
                ->route('agent.login')
                ->withErrors(['email' => 'This agent account is disabled. Contact admin.']);
        }

        return $next($request);
    }
}
