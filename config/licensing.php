<?php

return [

    'private_key_path' => env('LICENSE_PRIVATE_KEY_PATH', storage_path('keys/private.pem')),

    'public_key_path' => env('LICENSE_PUBLIC_KEY_PATH', storage_path('keys/public.pem')),

    /** Salt appended when hashing license keys (set in .env). */
    'key_salt' => env('LICENSE_KEY_SALT', ''),

    /** Free days for an account that signs in with no license yet (0 = none; the admin can grant a trial). */
    /** Time zone the portal shows and reads license end times in (server stores UTC). */
    'portal_timezone' => env('PORTAL_TIMEZONE', 'Africa/Mogadishu'),

    'trial_days' => (int) env('LICENSE_TRIAL_DAYS', 0),

    'jwt' => [
        'issuer' => env('LICENSE_JWT_ISS', env('APP_URL', 'http://localhost')),
        'audience' => env('LICENSE_JWT_AUD', 'sarif-auto'),
        /** Max JWT lifetime when license has no portal expiry; capped by licenses.expires_at when set. */
        'ttl_seconds' => (int) env('LICENSE_JWT_TTL', 60 * 60 * 24 * 30),
        /**
         * How long after its `exp` a token can still be swapped at /license/refresh (only while the
         * license is active, not revoked and still activated on that device). Stops a phone being
         * signed out just because it missed the renewal window while the paid license runs on.
         */
        'refresh_grace_seconds' => (int) env('LICENSE_JWT_REFRESH_GRACE', 60 * 60 * 24 * 365),
    ],

];
