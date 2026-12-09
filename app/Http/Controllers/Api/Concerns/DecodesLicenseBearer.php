<?php

namespace App\Http\Controllers\Api\Concerns;

use App\Services\LicenseJwtService;
use Illuminate\Http\Request;

/** Phone API calls authenticated with the license JWT the app got at activation. */
trait DecodesLicenseBearer
{
    private function decodeBearer(Request $request): ?object
    {
        $header = $request->header('Authorization', '');
        if (! is_string($header) || ! str_starts_with($header, 'Bearer ')) {
            return null;
        }
        $raw = trim(substr($header, 7));
        if ($raw === '') {
            return null;
        }

        try {
            return app(LicenseJwtService::class)->decode($raw);
        } catch (\InvalidArgumentException) {
            return null;
        }
    }
}
