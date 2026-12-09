<?php

namespace App\Http\Controllers;

use App\Http\Controllers\Api\Concerns\DecodesLicenseBearer;
use App\Services\AppReleaseService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

/**
 * GET /updates/latest.json — the self-update manifest the Nasiye app checks. The reply depends
 * on who asks (test client or not); see AppReleaseService.
 */
class UpdateManifestController extends Controller
{
    use DecodesLicenseBearer;

    public function __invoke(Request $request, AppReleaseService $releases): JsonResponse
    {
        [$accountId] = $releases->identify($request, $this->decodeBearer($request));

        $manifest = $releases->manifestForPhones($accountId);
        if ($manifest === null) {
            return response()->json(['message' => 'No release published'], 404);
        }

        return response()
            ->json($manifest, 200, [], JSON_UNESCAPED_SLASHES | JSON_UNESCAPED_UNICODE | JSON_PRETTY_PRINT)
            ->header('Cache-Control', 'no-store, max-age=0');
    }
}
