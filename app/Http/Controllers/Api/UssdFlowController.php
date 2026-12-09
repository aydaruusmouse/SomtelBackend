<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Api\Concerns\DecodesLicenseBearer;
use App\Http\Controllers\Controller;
use App\Models\UssdFlow;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

/** Transfer flows built on the portal; phones fetch them when the heartbeat's flows_version changes. */
class UssdFlowController extends Controller
{
    use DecodesLicenseBearer;

    public function index(Request $request): JsonResponse
    {
        if ($this->decodeBearer($request) === null) {
            return response()->json(['message' => 'Missing or invalid bearer token'], 401);
        }

        $flows = UssdFlow::catalog();

        return response()->json([
            'version' => substr(sha1(json_encode($flows)), 0, 16),
            'flows' => $flows,
        ]);
    }
}
