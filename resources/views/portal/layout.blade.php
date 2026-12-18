<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>@yield('title', 'Portal') — {{ config('app.name') }}</title>
    <link rel="icon" type="image/svg+xml" href="{{ asset('brand/shield.svg') }}">
    <link rel="preconnect" href="https://fonts.googleapis.com">
    <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
    <link href="https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:ital,wght@0,400;0,500;0,600;0,700;1,400&display=swap" rel="stylesheet">
    <style>
        :root {
            --font: 'Plus Jakarta Sans', ui-sans-serif, system-ui, sans-serif;
            --sidebar: #051016;
            --sidebar-hover: rgba(255,255,255,.06);
            --sidebar-border: rgba(255,255,255,.08);
            --accent: #1AC9E6;
            --accent-dim: rgba(26, 201, 230, .16);
            --accent-text: #0891b2;
            --brand-purple: #7C6CFF;
            --surface: #ffffff;
            --surface-2: #F4F7FB;
            --text: #0B1821;
            --text-secondary: #5C6770;
            --border: #D5DEE6;
            --success: #10b981;
            --success-bg: #ecfdf5;
            --warning: #d97706;
            --warning-bg: #fffbeb;
            --danger: #ef4444;
            --danger-bg: #fef2f2;
            --shadow: 0 1px 3px rgba(11, 24, 33, .06), 0 8px 24px rgba(11, 24, 33, .06);
            --shadow-lg: 0 4px 6px rgba(11, 24, 33, .04), 0 20px 48px rgba(11, 24, 33, .08);
            --radius: 12px;
            --radius-sm: 8px;
        }

        * { box-sizing: border-box; }
        html { -webkit-font-smoothing: antialiased; }
        body {
            margin: 0;
            font-family: var(--font);
            font-size: 15px;
            line-height: 1.55;
            color: var(--text);
            background: var(--surface-2);
        }

        a { color: var(--accent-text); text-decoration: none; transition: color .15s ease; }
        a:hover { color: var(--accent); }

        /* —— App shell (authenticated) —— */
        .app-shell {
            display: flex;
            min-height: 100vh;
        }

        .sidebar {
            width: 260px;
            flex-shrink: 0;
            background: linear-gradient(180deg, #051016 0%, #0B1821 55%, #0B1120 100%);
            color: #e2e8f0;
            display: flex;
            flex-direction: column;
            border-right: 1px solid var(--sidebar-border);
        }

        .sidebar-brand {
            padding: 1.75rem 1.15rem 1.5rem;
            border-bottom: 1px solid var(--sidebar-border);
        }

        .sidebar-brand-mark {
            display: flex;
            flex-direction: column;
            align-items: center;
            text-align: center;
            gap: 0.7rem;
        }

        .sidebar-brand-mark img {
            height: 54px;
            width: auto;
            max-width: 100%;
            display: block;
            object-fit: contain;
            filter: drop-shadow(0 6px 18px rgba(26, 201, 230, .22));
        }

        .sidebar-brand h1 {
            margin: 0;
            font-size: 1.05rem;
            font-weight: 700;
            letter-spacing: -0.02em;
            color: #f8fafc;
        }

        .sidebar-brand span {
            display: inline-block;
            font-size: 0.68rem;
            font-weight: 600;
            color: #94a3b8;
            letter-spacing: 0.08em;
            text-transform: uppercase;
            padding: 0.3rem 0.65rem;
            border-radius: 999px;
            background: rgba(255, 255, 255, .06);
            border: 1px solid rgba(255, 255, 255, .08);
        }

        .sidebar-nav {
            padding: 1rem 0.75rem;
            flex: 1;
        }

        .sidebar-nav a {
            display: flex;
            align-items: center;
            gap: 0.75rem;
            padding: 0.65rem 0.85rem;
            border-radius: var(--radius-sm);
            color: #94a3b8;
            font-weight: 500;
            font-size: 0.9rem;
            margin-bottom: 4px;
            transition: background .15s ease, color .15s ease;
        }

        .sidebar-nav a:hover {
            background: var(--sidebar-hover);
            color: #f1f5f9;
        }

        .sidebar-nav a.active {
            background: var(--accent-dim);
            color: #1AC9E6;
        }

        .sidebar-nav svg {
            width: 20px;
            height: 20px;
            opacity: 0.85;
            flex-shrink: 0;
        }

        .sidebar-footer {
            padding: 1rem 1.25rem;
            border-top: 1px solid var(--sidebar-border);
        }

        .sidebar-user {
            font-size: 0.8rem;
            color: #64748b;
            margin-bottom: 0.75rem;
            word-break: break-all;
        }

        .sidebar-user strong {
            display: block;
            color: #cbd5e1;
            font-weight: 600;
            font-size: 0.85rem;
        }

        .main {
            flex: 1;
            min-width: 0;
            background:
                radial-gradient(ellipse 80% 50% at 100% -20%, rgba(26, 201, 230, .10), transparent),
                radial-gradient(ellipse 60% 40% at 0% 100%, rgba(124, 108, 255, .08), transparent),
                var(--surface-2);
        }

        .main-inner {
            max-width: 1080px;
            margin: 0 auto;
            padding: 2rem 2rem 3rem;
        }

        .page-header {
            margin-bottom: 1.75rem;
        }

        .page-header h1 {
            margin: 0 0 0.35rem;
            font-size: 1.65rem;
            font-weight: 700;
            letter-spacing: -0.03em;
            color: var(--text);
        }

        .page-header p {
            margin: 0;
            color: var(--text-secondary);
            font-size: 0.95rem;
            max-width: 42rem;
        }

        /* —— Guest (login) —— */
        .guest-bg {
            min-height: 100vh;
            display: flex;
            align-items: center;
            justify-content: center;
            padding: 2rem;
            background:
                radial-gradient(ellipse 120% 80% at 50% -30%, rgba(26, 201, 230, .28), transparent 55%),
                radial-gradient(ellipse 80% 60% at 100% 100%, rgba(124, 108, 255, .18), transparent 50%),
                linear-gradient(165deg, #051016 0%, #0B1821 45%, #0B1120 100%);
        }

        .guest-card {
            width: 100%;
            max-width: 440px;
            background: rgba(255, 255, 255, .97);
            backdrop-filter: blur(20px);
            border-radius: 20px;
            padding: 2.5rem 2.15rem;
            box-shadow: var(--shadow-lg), 0 0 0 1px rgba(255,255,255,.2) inset;
        }

        .guest-card .brand-mini {
            display: flex;
            flex-direction: column;
            align-items: center;
            text-align: center;
            gap: 0.85rem;
            margin-bottom: 1.65rem;
        }

        .guest-card .brand-mini img {
            height: 62px;
            width: auto;
            max-width: min(100%, 300px);
            display: block;
            margin: 0 auto;
            object-fit: contain;
            filter: drop-shadow(0 8px 22px rgba(26, 201, 230, .18));
        }

        .guest-card .brand-mini h1 {
            margin: 0.15rem 0 0;
            font-size: 1.35rem;
            font-weight: 700;
            color: var(--text);
            letter-spacing: -0.02em;
        }

        .guest-card .brand-mini span {
            font-size: 0.72rem;
            color: var(--text-secondary);
            font-weight: 600;
            letter-spacing: 0.06em;
            text-transform: uppercase;
        }

        /* —— Cards & tables —— */
        .card {
            background: var(--surface);
            border-radius: var(--radius);
            border: 1px solid var(--border);
            box-shadow: var(--shadow);
            padding: 1.5rem 1.5rem;
            margin-bottom: 1.25rem;
        }

        .card--flush { padding: 0; overflow: hidden; }

        .table-wrap { overflow-x: auto; }

        table.data-table {
            width: 100%;
            min-width: 100%;
            border-collapse: collapse;
            font-size: 0.9rem;
            table-layout: auto;
        }

        .data-table--customers {
            min-width: 980px;
        }

        .table-wrap--fit {
            overflow-x: visible;
        }

        .data-table--fit {
            min-width: 0;
            width: 100%;
            table-layout: fixed;
        }

        .data-table--fit th,
        .data-table--fit td {
            white-space: normal;
            word-break: break-word;
            overflow-wrap: anywhere;
            padding: 0.75rem 0.85rem;
            font-size: 0.875rem;
            vertical-align: top;
        }

        .data-table--fit .col-data,
        .data-table--fit .col-status,
        .data-table--fit .col-remaining,
        .data-table--fit .col-note {
            white-space: normal;
        }

        .data-table--fit th.col-actions,
        .data-table--fit td.col-actions {
            width: 4.75rem;
            min-width: 4.75rem;
            white-space: nowrap;
            text-align: right;
        }

        .dashboard-tables-stack {
            display: grid;
            grid-template-columns: 1fr;
            gap: 1.25rem;
            margin-bottom: 1.5rem;
        }

        .data-table thead {
            background: linear-gradient(180deg, #f8fafc 0%, #f1f5f9 100%);
        }

        .data-table th {
            text-align: left;
            padding: 0.85rem 1rem;
            font-weight: 600;
            font-size: 0.72rem;
            text-transform: uppercase;
            letter-spacing: 0.06em;
            color: var(--text-secondary);
            border-bottom: 1px solid var(--border);
            white-space: nowrap;
        }

        .data-table td {
            padding: 0.9rem 1rem;
            border-bottom: 1px solid var(--border);
            vertical-align: middle;
        }

        .data-table .col-data {
            white-space: nowrap;
        }

        .data-table th.col-actions,
        .data-table td.col-actions {
            width: 10.5rem;
            min-width: 10.5rem;
            white-space: nowrap;
        }

        .data-table th.col-status,
        .data-table td.col-status,
        .data-table th.col-remaining,
        .data-table td.col-remaining {
            white-space: nowrap;
        }

        .data-table--fit th {
            white-space: normal;
            line-height: 1.35;
        }

        .data-table td.col-agent {
            white-space: nowrap;
        }

        .data-table td.col-agent .badge {
            vertical-align: middle;
        }

        .data-table tbody tr {
            transition: background .12s ease;
        }

        .data-table tbody tr:hover {
            background: #f8fafc;
        }

        .data-table tbody tr:last-child td {
            border-bottom: none;
        }

        .cell-mono {
            font-variant-numeric: tabular-nums;
            font-weight: 600;
            color: var(--text);
        }

        .badge {
            display: inline-flex;
            align-items: center;
            padding: 0.2rem 0.55rem;
            border-radius: 999px;
            font-size: 0.75rem;
            font-weight: 600;
        }

        .badge--ok { background: var(--success-bg); color: #047857; }
        .badge--muted { background: #f1f5f9; color: #64748b; }
        .badge--warn { background: var(--warning-bg); color: #b45309; }
        .badge--danger { background: var(--danger-bg); color: #b91c1c; }

        /* —— Devices page —— */
        .device-filters { display: flex; flex-wrap: wrap; gap: 0.5rem; margin: 0 0 1rem; }
        .device-filter {
            padding: 0.35rem 0.8rem; border-radius: 999px; border: 1px solid var(--border);
            background: var(--surface); color: var(--text-secondary); font-size: 0.85rem; font-weight: 600;
        }
        .device-filter span { margin-left: 0.3rem; opacity: .7; }
        .device-filter.active { background: var(--accent-dim); border-color: var(--accent); color: var(--accent-text); }
        .cell-sub { font-size: 0.78rem; color: var(--text-secondary); margin-top: 0.15rem; }
        .cell-error { max-width: 240px; }
        .text-danger { color: #b91c1c; }
        .text-warn { color: #b45309; }

        /* —— Buttons —— */
        .btn {
            display: inline-flex;
            align-items: center;
            justify-content: center;
            gap: 0.5rem;
            padding: 0.65rem 1.2rem;
            border-radius: 10px;
            font-family: var(--font);
            font-size: 0.875rem;
            font-weight: 600;
            border: none;
            cursor: pointer;
            transition: transform .12s ease, box-shadow .12s ease, background .15s ease;
            text-decoration: none !important;
        }

        .btn:active { transform: scale(0.98); }

        .btn--primary {
            background: linear-gradient(135deg, #00D2FF 0%, #2D65FF 55%, #7C6CFF 100%);
            color: #fff !important;
            box-shadow: 0 4px 14px rgba(45, 101, 255, .35);
        }

        .btn--primary:hover {
            box-shadow: 0 6px 20px rgba(124, 108, 255, .45);
            filter: brightness(1.05);
        }

        .btn--secondary {
            background: var(--surface);
            color: var(--text) !important;
            border: 1px solid var(--border);
            box-shadow: 0 1px 2px rgba(15, 23, 42, .04);
        }

        .btn--secondary:hover {
            background: #f8fafc;
            border-color: #cbd5e1;
        }

        .btn--tiny {
            padding: 0.35rem 0.65rem;
            font-size: 0.75rem;
            border-radius: 8px;
        }

        .cell-actions {
            display: flex;
            flex-wrap: nowrap;
            align-items: center;
            gap: 0.45rem;
            justify-content: flex-end;
        }

        .cell-actions .link-arrow { white-space: nowrap; }

        .btn--danger {
            background: linear-gradient(135deg, #ef4444 0%, #dc2626 100%);
            color: #fff !important;
            box-shadow: 0 4px 14px rgba(239, 68, 68, .3);
        }

        .btn--danger:hover { filter: brightness(1.06); }

        .list-filter { display: flex; flex-wrap: wrap; gap: 0.6rem; align-items: center; margin-bottom: 1rem; }
        .list-filter__search { flex: 1 1 240px; display: flex; align-items: center; gap: 0.5rem; padding: 0 0.75rem; background: #fff; border: 1px solid var(--border); border-radius: 10px; color: #94a3b8; }
        .list-filter__search:focus-within { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-dim); }
        .list-filter__search input { flex: 1; border: 0; outline: 0; background: transparent; padding: 0.55rem 0; font: inherit; font-size: 0.875rem; color: inherit; min-width: 0; }
        .list-filter__date { display: flex; align-items: center; gap: 0.4rem; font-size: 0.75rem; font-weight: 600; color: #64748b; text-transform: uppercase; letter-spacing: .04em; }
        .list-filter__date input { padding: 0.45rem 0.6rem; border: 1px solid var(--border); border-radius: 10px; font: inherit; font-size: 0.85rem; background: #fff; color: inherit; }
        .list-filter__date input:focus { outline: 0; border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-dim); }
        @media (max-width: 640px) { .list-filter__date { flex: 1 1 45%; } .list-filter__date input { flex: 1; } }
        .btn-row { display: flex; flex-wrap: wrap; gap: 0.75rem; align-items: center; margin-top: 1rem; }

        /* —— Modal —— */
        .modal-backdrop {
            display: none;
            position: fixed;
            inset: 0;
            z-index: 80;
            align-items: flex-start;
            justify-content: center;
            padding: 4vh 1.25rem 2rem;
            overflow: auto;
            background: rgba(5, 16, 22, .55);
            backdrop-filter: blur(6px);
        }
        .modal-backdrop.is-open { display: flex; }
        .modal-card {
            width: 100%;
            max-width: 640px;
            background: #fff;
            border-radius: 20px;
            padding: 1.5rem 1.5rem 1.35rem;
            box-shadow: var(--shadow-lg);
            margin-bottom: 2rem;
        }
        .modal-head {
            display: flex;
            align-items: flex-start;
            justify-content: space-between;
            gap: 1rem;
            margin-bottom: 1.25rem;
        }
        .modal-head h2 {
            margin: 0;
            font-size: 1.2rem;
            font-weight: 700;
            letter-spacing: -0.02em;
        }
        .modal-head p {
            margin: 0.3rem 0 0;
            color: var(--text-secondary);
            font-size: 0.85rem;
        }
        .modal-close {
            border: none;
            background: #f1f5f9;
            width: 36px;
            height: 36px;
            border-radius: 10px;
            font-size: 1.35rem;
            line-height: 1;
            cursor: pointer;
            color: var(--text-secondary);
            flex-shrink: 0;
        }
        .modal-close:hover { background: #e2e8f0; color: var(--text); }
        body.modal-open { overflow: hidden; }

        /* —— Forms —— */
        .form-grid {
            display: grid;
            gap: 1.25rem;
        }

        @media (min-width: 640px) {
            .form-grid--2 { grid-template-columns: 1fr 1fr; }
        }

        .field label {
            display: block;
            font-size: 0.8rem;
            font-weight: 600;
            color: var(--text);
            margin-bottom: 0.4rem;
        }

        .hint {
            font-size: 0.8rem;
            color: var(--text-secondary);
            margin-top: 0.35rem;
            line-height: 1.4;
        }

        .field .hint { margin-top: 0.35rem; }

        .field input[type="text"],
        .field input[type="email"],
        .field input[type="password"],
        .field input[type="number"],
        .field input[type="date"],
        .field select,
        .field textarea {
            width: 100%;
            padding: 0.7rem 0.9rem;
            border: 1px solid var(--border);
            border-radius: 10px;
            font-family: var(--font);
            font-size: 0.95rem;
            color: var(--text);
            background: #fff;
            transition: border-color .15s ease, box-shadow .15s ease;
        }

        .field input:focus,
        .field select:focus,
        .field textarea:focus {
            outline: none;
            border-color: #1AC9E6;
            box-shadow: 0 0 0 3px rgba(34, 211, 238, .2);
        }

        .check {
            display: flex;
            align-items: center;
            gap: 0.5rem;
            font-size: 0.875rem;
            color: var(--text-secondary);
            font-weight: 500;
        }

        .check input { width: 1.05rem; height: 1.05rem; accent-color: #0891b2; }

        .error {
            color: var(--danger);
            font-size: 0.85rem;
            margin: 0.35rem 0 0;
        }

        /* —— Flash & stats —— */
        .flash {
            padding: 1rem 1.15rem;
            border-radius: var(--radius-sm);
            margin-bottom: 1.25rem;
            font-size: 0.9rem;
            border: 1px solid transparent;
        }

        .flash--success {
            background: var(--success-bg);
            border-color: #a7f3d0;
            color: #065f46;
        }

        .flash--warn {
            background: var(--warning-bg);
            border-color: #fcd34d;
            color: #92400e;
        }

        .stat-grid {
            display: grid;
            grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
            gap: 1rem;
            margin-bottom: 1.5rem;
        }

        .stat-card {
            background: var(--surface);
            border: 1px solid var(--border);
            border-radius: var(--radius);
            padding: 1.25rem 1.35rem;
            box-shadow: var(--shadow);
            position: relative;
            overflow: hidden;
        }

        .stat-card::before {
            content: '';
            position: absolute;
            top: 0; left: 0; right: 0;
            height: 3px;
            background: linear-gradient(90deg, #1AC9E6, #7C6CFF);
            opacity: 0.9;
        }

        .stat-card .stat-value {
            font-size: 1.85rem;
            font-weight: 700;
            letter-spacing: -0.03em;
            color: var(--text);
            line-height: 1.2;
        }

        .stat-card .stat-label {
            font-size: 0.8rem;
            font-weight: 500;
            color: var(--text-secondary);
            margin-top: 0.25rem;
        }

        .stat-delta {
            font-size: 0.75rem;
            font-weight: 600;
            color: var(--text-secondary);
            margin-top: 0.45rem;
            line-height: 1.35;
        }
        .stat-delta.up { color: #047857; }
        .stat-delta.down { color: #b91c1c; }
        .stat-card--ok::before { background: linear-gradient(90deg, #10b981, #1AC9E6); }
        .stat-card--warn::before { background: linear-gradient(90deg, #f59e0b, #f97316); }
        .stat-card--danger::before { background: linear-gradient(90deg, #ef4444, #f97316); }

        .chart-grid {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: 1.25rem;
            margin-bottom: 1.5rem;
        }
        @media (max-width: 900px) {
            .chart-grid { grid-template-columns: 1fr; }
        }
        .chart-card h2 {
            margin: 0;
            font-size: 1.05rem;
            font-weight: 700;
        }
        .chart-card .hint { margin: 0.35rem 0 1rem; }
        .chart-card canvas { width: 100% !important; height: 220px !important; }

        .link-arrow {
            font-weight: 600;
            font-size: 0.875rem;
        }

        .pagination-bar {
            display: flex;
            align-items: center;
            justify-content: space-between;
            flex-wrap: wrap;
            gap: 0.75rem;
            margin-top: 1rem;
            padding: 0 0.25rem;
        }

        .pagination-bar a {
            font-weight: 600;
            font-size: 0.875rem;
        }

        .pagination-bar span { color: var(--text-secondary); font-size: 0.875rem; }

        /* —— License detail —— */
        .license-block {
            padding: 1.25rem 0;
            border-bottom: 1px solid var(--border);
        }

        .license-block:last-child { border-bottom: none; padding-bottom: 0; }

        .license-title {
            font-weight: 600;
            font-size: 0.95rem;
            margin-bottom: 0.35rem;
        }

        /* —— Customer detail (agent) —— */
        .page-toolbar {
            display: flex;
            align-items: center;
            justify-content: space-between;
            flex-wrap: wrap;
            gap: 0.75rem;
            margin-bottom: 1.25rem;
        }

        .page-back-link {
            display: inline-flex;
            align-items: center;
            gap: 0.35rem;
            font-weight: 600;
            font-size: 0.875rem;
            color: var(--text-secondary);
            text-decoration: none;
            transition: color .12s ease;
        }

        .page-back-link:hover { color: var(--accent); }

        .customer-profile-card {
            margin-bottom: 1.25rem;
            padding: 1.35rem 1.5rem;
        }

        .customer-profile-top {
            display: flex;
            flex-wrap: wrap;
            align-items: flex-start;
            justify-content: space-between;
            gap: 1rem 1.5rem;
            margin-bottom: 1.35rem;
        }

        .customer-profile-name {
            margin: 0.2rem 0 0.55rem;
            font-size: 1.5rem;
            font-weight: 700;
            letter-spacing: -0.02em;
            color: var(--text);
            line-height: 1.2;
        }

        .customer-profile-sub {
            margin: 0;
            color: var(--text-secondary);
            font-size: 0.9rem;
        }

        .customer-profile-badge {
            align-self: flex-start;
        }

        .detail-meta-grid {
            display: grid;
            grid-template-columns: repeat(auto-fill, minmax(9.5rem, 1fr));
            gap: 1rem 1.25rem;
            padding-top: 1.25rem;
            border-top: 1px solid var(--border);
        }

        .detail-meta-item {
            min-width: 0;
        }

        .detail-meta-label {
            display: block;
            margin-bottom: 0.3rem;
            font-size: 0.68rem;
            font-weight: 700;
            text-transform: uppercase;
            letter-spacing: 0.07em;
            color: var(--text-secondary);
        }

        .detail-meta-value {
            display: block;
            font-size: 0.95rem;
            font-weight: 600;
            color: var(--text);
            word-break: break-word;
        }

        .license-card {
            padding: 1.15rem 1.25rem;
            border: 1px solid var(--border);
            border-radius: var(--radius-sm);
            background: linear-gradient(180deg, #fafbfc 0%, #fff 100%);
            margin-bottom: 0.85rem;
        }

        .license-card:last-child { margin-bottom: 0; }

        .license-card-header {
            display: flex;
            flex-wrap: wrap;
            align-items: center;
            justify-content: space-between;
            gap: 0.5rem 1rem;
            margin-bottom: 1rem;
        }

        .license-card-title {
            font-weight: 700;
            font-size: 1rem;
            color: var(--text);
        }

        .license-card-title span {
            font-weight: 500;
            color: var(--text-secondary);
        }

        .license-metrics {
            display: grid;
            grid-template-columns: repeat(auto-fill, minmax(7.5rem, 1fr));
            gap: 0.85rem 1rem;
        }

        .license-metric-label {
            display: block;
            font-size: 0.68rem;
            font-weight: 700;
            text-transform: uppercase;
            letter-spacing: 0.06em;
            color: var(--text-secondary);
            margin-bottom: 0.25rem;
        }

        .license-metric-value {
            font-size: 0.92rem;
            font-weight: 600;
            color: var(--text);
        }

        .license-note {
            margin: 1rem 0 0;
            padding: 0.75rem 0.9rem;
            border-radius: var(--radius-sm);
            font-size: 0.875rem;
            line-height: 1.45;
        }

        .license-note--warn {
            background: #fffbeb;
            border: 1px solid #fde68a;
            color: #92400e;
        }

        .license-note--danger {
            background: var(--danger-bg);
            border: 1px solid #fecaca;
            color: #991b1b;
        }

        .license-devices {
            margin: 1rem 0 0;
            padding-top: 0.85rem;
            border-top: 1px dashed var(--border);
        }

        .license-devices-title {
            margin: 0 0 0.5rem;
            font-size: 0.72rem;
            font-weight: 700;
            text-transform: uppercase;
            letter-spacing: 0.06em;
            color: var(--text-secondary);
        }

        .license-devices-list {
            margin: 0;
            padding: 0;
            list-style: none;
        }

        .license-devices-list li {
            padding: 0.45rem 0;
            font-size: 0.875rem;
            color: var(--text-secondary);
            border-bottom: 1px solid var(--border);
        }

        .license-devices-list li:last-child { border-bottom: none; padding-bottom: 0; }

        .section-card-head {
            padding: 1rem 1.25rem 0.5rem;
        }

        .section-card-head h2 {
            margin: 0;
            font-size: 1.05rem;
            font-weight: 700;
        }

        .section-card-head .hint { margin: 0.35rem 0 0; }

        .section-card-body { padding: 0 1.25rem 1.25rem; }

        .secret-box {
            margin-top: 0.75rem;
            padding: 1rem 1.1rem;
            background: #f8fafc;
            border: 1px dashed var(--border);
            border-radius: var(--radius-sm);
            font-family: ui-monospace, monospace;
            font-size: 0.88rem;
            word-break: break-all;
            line-height: 1.6;
        }

        .secret-box strong { color: var(--text); font-family: var(--font); font-size: 0.75rem; text-transform: uppercase; letter-spacing: 0.04em; }

        @media (max-width: 900px) {
            .app-shell { flex-direction: column; }
            .sidebar {
                width: 100%;
                flex-direction: row;
                flex-wrap: wrap;
                align-items: center;
            }
            .sidebar-brand { border-bottom: none; border-right: 1px solid var(--sidebar-border); flex: 1; min-width: 200px; }
            .sidebar-nav { display: flex; flex-wrap: wrap; flex: 2; padding: 0.75rem; }
            .sidebar-nav a { margin-bottom: 0; margin-right: 4px; }
            .sidebar-footer { width: 100%; border-top: 1px solid var(--sidebar-border); display: flex; align-items: center; justify-content: space-between; gap: 1rem; }
            .main-inner { padding: 1.25rem 1rem 2rem; }
        }

        /* Turbo: loading state on main frame */
        turbo-frame#portal-main[busy] {
            opacity: 0.65;
            pointer-events: none;
            transition: opacity 0.15s ease;
        }
    </style>
    @stack('head')
</head>
<body>
@php
    $routeName = request()->route()?->getName() ?? '';
    $isAdmin = auth('web')->check();
    $isAgent = auth('agent')->check();
    $signedIn = $isAdmin || $isAgent;
@endphp
@if($signedIn)
<div class="app-shell">
    <aside class="sidebar" aria-label="Main navigation">
        <div class="sidebar-brand">
            <div class="sidebar-brand-mark">
                <div>
                    <img src="{{ asset('brand/logo-dark.png') }}" alt="SUGE Exchange">
                    <span>{{ $isAgent ? 'Agent portal' : 'License portal' }}</span>
                </div>
            </div>
        </div>
        <nav class="sidebar-nav" id="portal-sidebar-nav">
            @if($isAdmin)
            <a href="{{ route('portal.dashboard') }}" data-turbo-frame="portal-main" class="{{ $routeName === 'portal.dashboard' ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 9l9-7 9 7v11a2 2 0 01-2 2H5a2 2 0 01-2-2z"/><path d="M9 22V12h6v10"/></svg>
                Dashboard
            </a>
            <a href="{{ route('portal.customers.index') }}" data-turbo-frame="portal-main" class="{{ in_array($routeName, ['portal.customers.index', 'portal.customers.show', 'portal.customers.create'], true) ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17 21v-2a4 4 0 00-4-4H5a4 4 0 00-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 00-3-3.87M16 3.13a4 4 0 010 7.75"/></svg>
                Customers
            </a>
            <a href="{{ route('portal.billing.index') }}" data-turbo-frame="portal-main" class="{{ str_starts_with((string) $routeName, 'portal.billing.') ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="2" y="5" width="20" height="14" rx="2"/><path d="M2 10h20"/></svg>
                Billing
            </a>
            <a href="{{ route('portal.devices.index') }}" data-turbo-frame="portal-main" class="{{ in_array($routeName, ['portal.devices.index', 'portal.devices.show'], true) ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="5" y="2" width="14" height="20" rx="2"/><path d="M12 18h.01"/></svg>
                Devices
            </a>
            <a href="{{ route('portal.ussd-flows.index') }}" data-turbo-frame="portal-main" class="{{ in_array($routeName, ['portal.ussd-flows.index', 'portal.ussd-flows.create', 'portal.ussd-flows.edit'], true) ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="5" cy="6" r="2"/><circle cx="5" cy="18" r="2"/><circle cx="19" cy="12" r="2"/><path d="M7 6h4a2 2 0 012 2v8a2 2 0 01-2 2H7M13 12h4"/></svg>
                USSD flows
            </a>
            <a href="{{ route('portal.app-updates.index') }}" data-turbo-frame="portal-main" class="{{ $routeName === 'portal.app-updates.index' ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M12 3v12M7 10l5 5 5-5"/><path d="M5 21h14"/></svg>
                App updates
            </a>
            <a href="{{ route('portal.agents.index') }}" data-turbo-frame="portal-main" class="{{ in_array($routeName, ['portal.agents.index', 'portal.agents.show', 'portal.agents.create'], true) ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M20 21v-2a4 4 0 00-4-4H8a4 4 0 00-4 4v2"/><circle cx="12" cy="7" r="4"/></svg>
                Agents
            </a>
            @else
            <a href="{{ route('agent.dashboard') }}" data-turbo-frame="portal-main" class="{{ $routeName === 'agent.dashboard' ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 9l9-7 9 7v11a2 2 0 01-2 2H5a2 2 0 01-2-2z"/><path d="M9 22V12h6v10"/></svg>
                Dashboard
            </a>
            <a href="{{ route('agent.customers.index') }}" data-turbo-frame="portal-main" class="{{ in_array($routeName, ['agent.customers.index', 'agent.customers.show', 'agent.customers.create'], true) ? 'active' : '' }}">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17 21v-2a4 4 0 00-4-4H5a4 4 0 00-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 00-3-3.87M16 3.13a4 4 0 010 7.75"/></svg>
                My customers
            </a>
            @endif
        </nav>
        <div class="sidebar-footer">
            <div class="sidebar-user">
                Signed in as
                <strong>{{ $isAgent ? auth('agent')->user()->email : auth('web')->user()->email }}</strong>
                @if($isAgent)
                    <span style="display:block;margin-top:0.25rem;color:#1AC9E6;font-weight:700;letter-spacing:0.04em;">{{ auth('agent')->user()->code }}</span>
                @endif
            </div>
            <form action="{{ $isAgent ? route('agent.logout') : route('portal.logout') }}" method="post" style="margin:0;" data-turbo="false">
                @csrf
                <button type="submit" class="btn btn--secondary" style="width:100%;">Log out</button>
            </form>
        </div>
    </aside>
    <main class="main">
        <div class="main-inner">
            <turbo-frame id="portal-main" data-turbo-action="advance">
                @if(session('status'))
                    <div class="flash flash--success">{{ session('status') }}</div>
                @endif
                @yield('content')
            </turbo-frame>
        </div>
    </main>
</div>
@else
<div class="guest-bg">
    @if(session('status'))
        <div class="flash flash--success" style="position:fixed;top:1rem;left:50%;transform:translateX(-50%);max-width:90%;z-index:10;">{{ session('status') }}</div>
    @endif
    @yield('content')
</div>
@endif
<script src="https://unpkg.com/@hotwired/turbo@8.0.13/dist/turbo.es2017-umd.js"></script>
<script>
    (function () {
        function normalizePath(path) {
            var p = path.replace(/\/$/, '') || '/';
            if (p === '') p = '/';
            return p;
        }

        function updatePortalSidebarActive() {
            var nav = document.getElementById('portal-sidebar-nav');
            if (!nav) return;
            var p = normalizePath(window.location.pathname);
            nav.querySelectorAll('a[data-turbo-frame="portal-main"]').forEach(function (a) {
                var u = normalizePath(new URL(a.getAttribute('href'), window.location.origin).pathname);
                a.classList.remove('active');
                if (u === '/portal/customers' || u.endsWith('/portal/customers')) {
                    if (p.startsWith('/portal/customers')) a.classList.add('active');
                } else if (u === '/portal/agents' || u.endsWith('/portal/agents')) {
                    if (p.startsWith('/portal/agents')) a.classList.add('active');
                } else if (u === '/agent/customers' || u.endsWith('/agent/customers')) {
                    if (p.startsWith('/agent/customers')) a.classList.add('active');
                } else if (u === '/agent' || u.endsWith('/agent')) {
                    if (p === '/agent') a.classList.add('active');
                } else if (u === '/portal' || u.endsWith('/portal')) {
                    if (p === '/portal') a.classList.add('active');
                }
            });
        }

        document.addEventListener('turbo:frame-load', function (e) {
            if (e.target && e.target.id === 'portal-main') {
                window.scrollTo({ top: 0, behavior: 'smooth' });
                updatePortalSidebarActive();
                syncModalBodyLock();
            }
        });
        document.addEventListener('turbo:load', updatePortalSidebarActive);
        document.addEventListener('DOMContentLoaded', updatePortalSidebarActive);

        window.openModal = function (id) { openModal(id); };
        function openModal(id) {
            var el = document.getElementById(id);
            if (!el) return;
            el.classList.add('is-open');
            document.body.classList.add('modal-open');
        }
        function closeModals() {
            document.querySelectorAll('.modal-backdrop.is-open').forEach(function (el) {
                el.classList.remove('is-open');
            });
            document.body.classList.remove('modal-open');
        }
        function syncModalBodyLock() {
            if (document.querySelector('.modal-backdrop.is-open')) {
                document.body.classList.add('modal-open');
            } else {
                document.body.classList.remove('modal-open');
            }
        }
        document.addEventListener('click', function (e) {
            var editBtn = e.target.closest('[data-edit-action]');
            if (editBtn) {
                e.preventDefault();
                var modalId = editBtn.getAttribute('data-open-modal');
                var modal = document.getElementById(modalId);
                if (!modal) return;
                var form = modal.querySelector('form');
                if (form) {
                    form.action = editBtn.getAttribute('data-edit-action');
                    form.querySelectorAll('[data-edit-field]').forEach(function (input) {
                        var key = input.getAttribute('data-edit-field');
                        var val = editBtn.getAttribute('data-' + key);
                        if (val === null) return;
                        if (input.tagName === 'SELECT') {
                            input.value = val;
                        } else {
                            input.value = val;
                        }
                    });
                    var pw = form.querySelector('input[name="password"]');
                    if (pw) pw.value = '';
                }
                openModal(modalId);
                return;
            }
            var openBtn = e.target.closest('[data-open-modal]');
            if (openBtn) {
                e.preventDefault();
                openModal(openBtn.getAttribute('data-open-modal'));
                return;
            }
            if (e.target.closest('[data-close-modal]')) {
                e.preventDefault();
                closeModals();
                return;
            }
            if (e.target.classList && e.target.classList.contains('modal-backdrop')) {
                closeModals();
            }
        });
        document.addEventListener('keydown', function (e) {
            if (e.key === 'Escape') closeModals();
        });
        document.addEventListener('turbo:load', syncModalBodyLock);
        document.addEventListener('DOMContentLoaded', syncModalBodyLock);
    })();
</script>
</body>
</html>
