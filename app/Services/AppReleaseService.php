<?php

namespace App\Services;

use App\Models\AppAccount;
use App\Models\AppReleaseRollout;
use App\Models\DeviceStatus;
use Illuminate\Http\Request;

/**
 * Nasiye releases offered to phones (Portal → App updates).
 *
 * Files: resources/updates/latest.json = the newest release (tools/make_update.sh), and
 * resources/updates/releases/<versionCode>.json = every published release, so a phone that
 * isn't offered the newest one still gets the newest one it IS offered. APKs: public/updates/.
 *
 * Each release has a mode:
 *  - testers  (default for a new release): only customers marked "Test client"
 *  - everyone: all phones
 *  - paused:   nobody
 *
 * Who is asking: app 1.4.11+ sends its license token. Older apps send nothing, so they are
 * matched by network address to their own recent heartbeat (which does carry the token) —
 * only when exactly one customer's phones used that address in the last few minutes.
 */
class AppReleaseService
{
    /** Heartbeats come every 3 minutes while Nasiye is on. */
    public const IP_MATCH_MINUTES = 20;

    private function dir(): string
    {
        return rtrim((string) config('updates.manifest_dir', resource_path('updates')), '/');
    }

    private function apkDir(): string
    {
        return rtrim((string) config('updates.apk_dir', public_path('updates')), '/');
    }

    private function readManifest(string $path): ?array
    {
        if (! is_file($path)) {
            return null;
        }
        $json = json_decode((string) file_get_contents($path), true);

        return is_array($json) && isset($json['versionCode'], $json['url'], $json['sha256']) ? $json : null;
    }

    /** The newest published release, or null when missing/broken. */
    public function current(): ?array
    {
        return $this->readManifest($this->dir().'/latest.json');
    }

    /** All published releases, newest first, keyed by versionCode. */
    public function releases(): array
    {
        $all = [];
        foreach (glob($this->dir().'/releases/*.json') ?: [] as $path) {
            if ($m = $this->readManifest($path)) {
                $all[(int) $m['versionCode']] = $m;
            }
        }
        if ($current = $this->current()) {
            $all[(int) $current['versionCode']] = $current;
        }
        krsort($all);

        return $all;
    }

    public function rolloutFor(int $versionCode): ?AppReleaseRollout
    {
        try {
            return AppReleaseRollout::query()->where('version_code', $versionCode)->first();
        } catch (\Illuminate\Database\QueryException $e) {
            report($e);

            return null;
        }
    }

    /** @return array<int,string> versionCode => mode, for the given versions */
    private function modes(array $versionCodes): array
    {
        try {
            $rows = AppReleaseRollout::query()->whereIn('version_code', $versionCodes)->pluck('mode', 'version_code')->all();
        } catch (\Illuminate\Database\QueryException $e) {
            // Not migrated yet: behave like before (everyone gets the newest) rather than block updates.
            report($e);

            return array_fill_keys($versionCodes, AppReleaseRollout::EVERYONE);
        }
        $out = [];
        foreach ($versionCodes as $code) {
            $out[$code] = $rows[$code] ?? AppReleaseRollout::TESTERS;
        }

        return $out;
    }

    public function modeFor(int $versionCode): string
    {
        return $this->modes([$versionCode])[$versionCode];
    }

    public function isTester(?int $accountId): bool
    {
        if (! $accountId) {
            return false;
        }
        try {
            return (bool) AppAccount::query()->whereKey($accountId)->value('update_tester');
        } catch (\Illuminate\Database\QueryException $e) {
            report($e);

            return false;
        }
    }

    /**
     * Which customer is checking for updates: from the license token, else from the network
     * address of their recent heartbeat. [accountId|null, 'token'|'ip'|null]
     */
    public function identify(Request $request, ?object $claims): array
    {
        $aid = $claims !== null ? (int) ($claims->aid ?? 0) : 0;
        if ($aid > 0) {
            return [$aid, 'token'];
        }
        $ip = $request->ip();
        if (! $ip) {
            return [null, null];
        }
        try {
            $accounts = DeviceStatus::query()
                ->where('last_ip', $ip)
                ->where('last_seen_at', '>=', now()->subMinutes(self::IP_MATCH_MINUTES))
                ->distinct()
                ->pluck('app_account_id');
        } catch (\Illuminate\Database\QueryException $e) {
            report($e);

            return [null, null];
        }

        // Several customers behind one address (shared mobile network): can't tell who it is.
        return $accounts->count() === 1 ? [(int) $accounts->first(), 'ip'] : [null, null];
    }

    /** What /updates/latest.json returns to the phone of [accountId] (null = unknown phone). */
    public function manifestForPhones(?int $accountId = null): ?array
    {
        $releases = $this->releases();
        if ($releases === []) {
            return null;
        }
        $modes = $this->modes(array_keys($releases));
        $tester = null;
        foreach ($releases as $code => $release) {
            $offered = match ($modes[$code]) {
                AppReleaseRollout::EVERYONE => true,
                AppReleaseRollout::TESTERS => $tester ??= $this->isTester($accountId),
                default => false,
            };
            if ($offered && $this->apkExists($release)) {
                return $release;
            }
        }

        // Nothing offered. The app only installs a higher versionCode than its own: 0 = "up to date".
        // url/sha256 stay valid so every app build still parses the manifest.
        $newest = reset($releases);

        return [
            'versionCode' => 0,
            'versionName' => '',
            'url' => $newest['url'],
            'sha256' => $newest['sha256'],
            'notes' => '',
            'mandatory' => false,
            'held' => true,
        ];
    }

    public function apkExists(array $release): bool
    {
        $name = basename((string) $release['url']);

        return $name !== '' && is_file($this->apkDir().'/'.$name);
    }
}
