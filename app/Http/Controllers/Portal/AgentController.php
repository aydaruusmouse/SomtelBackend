<?php

namespace App\Http\Controllers\Portal;

use App\Support\ListFilter;
use App\Http\Controllers\Controller;
use App\Models\Agent;
use App\Models\AppAccount;
use Illuminate\Http\RedirectResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\ValidationException;
use Illuminate\View\View;

class AgentController extends Controller
{
    public function index(Request $request): View
    {
        $agents = ListFilter::from($request)->apply(Agent::query(), ['name', 'phone', 'email', 'code'])
            ->withCount('customers')
            ->orderByDesc('id')
            ->simplePaginate(20)
            ->withQueryString();

        return view('portal.agents.index', compact('agents'));
    }

    public function create(): RedirectResponse
    {
        return redirect()->route('portal.agents.index', ['new' => 1]);
    }

    public function store(Request $request): RedirectResponse
    {
        $data = $request->validate([
            'name' => ['required', 'string', 'max:255'],
            'phone' => ['required', 'string', 'max:32'],
            'email' => ['required', 'email', 'max:255', 'unique:agents,email'],
            'password' => ['required', 'string', 'min:6', 'max:255'],
            'exchange_commission' => ['nullable', 'numeric', 'min:0', 'max:100'],
        ]);

        $phone = AppAccount::normalizePhone($data['phone']);
        if (strlen($phone) < 8 || strlen($phone) > 15) {
            return redirect()->route('portal.agents.index', ['new' => 1])
                ->withInput()
                ->withErrors(['phone' => 'Phone must be 8–15 digits.']);
        }
        if (Agent::query()->where('phone', $phone)->exists()) {
            return redirect()->route('portal.agents.index', ['new' => 1])
                ->withInput()
                ->withErrors(['phone' => 'An agent with this phone already exists.']);
        }

        $agent = Agent::query()->create([
            'name' => $data['name'],
            'phone' => $phone,
            'email' => strtolower($data['email']),
            'password' => $data['password'],
            'code' => Agent::generateCode(),
            'exchange_commission' => $data['exchange_commission'] ?? 0,
            'is_active' => true,
        ]);

        return redirect()
            ->route('portal.agents.show', $agent)
            ->with('plain_agent_password', $data['password'])
            ->with('status', 'Agent registered. Share the login and mark code with them once.');
    }

    public function show(Request $request, Agent $agent): View
    {
        $agent->loadCount('customers');
        $customers = ListFilter::from($request)->apply($agent->customers()->getQuery(), ['username', 'name', 'phone', 'exchange_number'])
            ->with(['licenses' => fn ($q) => $q->orderByDesc('id')])
            ->orderByDesc('id')
            ->simplePaginate(20)
            ->withQueryString();
        $agents = Agent::query()->orderBy('name')->get(['id', 'name', 'code', 'is_active']);

        return view('portal.agents.show', compact('agent', 'customers', 'agents'));
    }

    public function toggleActive(Agent $agent): RedirectResponse
    {
        $agent->update(['is_active' => ! $agent->is_active]);

        return back()->with(
            'status',
            $agent->is_active ? 'Agent is active again.' : 'Agent disabled. They cannot sign in.'
        );
    }

    public function update(Request $request, Agent $agent): RedirectResponse
    {
        try {
            $data = $request->validate([
                'name' => ['required', 'string', 'max:255'],
                'phone' => ['required', 'string', 'max:32'],
                'email' => ['required', 'email', 'max:255', 'unique:agents,email,'.$agent->id],
                'password' => ['nullable', 'string', 'min:6', 'max:255'],
                'exchange_commission' => ['required', 'numeric', 'min:0', 'max:100'],
            ]);
        } catch (ValidationException $e) {
            return back()->withErrors($e->errors())->withInput()
                ->with('open_edit', 'agent')
                ->with('edit_agent_id', $agent->id);
        }

        $phone = AppAccount::normalizePhone($data['phone']);
        if (strlen($phone) < 8 || strlen($phone) > 15) {
            return back()->withInput()->with('open_edit', 'agent')->with('edit_agent_id', $agent->id)
                ->withErrors(['phone' => 'Phone must be 8–15 digits.']);
        }
        if (Agent::query()->where('phone', $phone)->where('id', '!=', $agent->id)->exists()) {
            return back()->withInput()->with('open_edit', 'agent')->with('edit_agent_id', $agent->id)
                ->withErrors(['phone' => 'An agent with this phone already exists.']);
        }

        $updates = [
            'name' => $data['name'],
            'phone' => $phone,
            'email' => strtolower($data['email']),
            'exchange_commission' => $data['exchange_commission'],
        ];
        if (! empty($data['password'])) {
            $updates['password'] = $data['password'];
        }
        $agent->update($updates);

        return back()->with('status', 'Agent details updated.');
    }
}
