<?php

/*
 * Companies a portal "USSD flow" can belong to, and the defaults a new flow starts with when the
 * admin picks that company. Edit here to change the defaults (then `php artisan config:clear`).
 *
 * sms_channels — SMS-mode triggers: an SMS from `sender` matching `format` = money in → the app
 *   sends its {AMOUNT} dollars. When two channels report the same deposit, the first one wins.
 *     sender   = the SMS sender name exactly as the phone shows it.
 *     format   = the SMS with its changing parts replaced: {AMOUNT} (dollars, required), {BALANCE},
 *                {RECIPIENT}, {NAME}, {ANY}. Spacing and capitals don't matter.
 *     currency = what {AMOUNT} is in. Only USD channels send.
 *
 * own_balance_check — false: the app's built-in balance check (Telesom *800#, $0.50 minimum); the
 *   flow form hides the balance fields. true: the flow sets its own balance code / formats / minimum:
 *   dial the code, the app types the PIN into its popup, reads the dollar balance with the first
 *   format that matches (balance screen and the transfer's last screen), and while it is at least
 *   min_transfer sends again, closing the last screen with Cancel.
 */
return [
    'default_company' => 'telesom',

    'companies' => [
        'telesom' => [
            'label' => 'Telesom (ZAAD)',
            'own_balance_check' => true,
            // Formats may stay empty: the app's built-in ZAAD reader then reads the *800# screen.
            'formats_optional' => true,
            // Long (default): *800# -> Service PIN -> 1 (Itus Hadhaaga) -> balance screen -> OK.
            'balance_mode' => 'long',
            'balance_steps' => [
                ['type' => 'dial', 'value' => '*800#'],
                ['type' => 'pin1', 'value' => ''],
                ['type' => 'input', 'value' => '1'],
            ],
            'balance_formats' => [],
            'min_transfer' => '0.50',
            // Steps filled in when the admin picks Short or Long (then editable).
            'balance_presets' => [
                'short' => [['type' => 'dial', 'value' => '*800#'], ['type' => 'pin1', 'value' => '']],
                'long' => [
                    ['type' => 'dial', 'value' => '*800#'],
                    ['type' => 'pin1', 'value' => ''],
                    ['type' => 'input', 'value' => '1'],
                ],
            ],
            'sms_channels' => [
                [
                    // "[-[-ADEEGA SARIFKA-]-] Tixraac: 15326537922, Waxaad $0.4 u sariftay SLSH4,400"
                    'sender' => '898',
                    'format' => 'Waxaad ${AMOUNT} u sariftay',
                    'currency' => 'USD',
                ],
                [
                    // Same deposit copy from 222 — whichever of 898 / 222 lands first is sent.
                    'sender' => '222',
                    'format' => 'Waxaad ${AMOUNT} u sariftay',
                    'currency' => 'USD',
                ],
            ],
        ],

        'somtel' => [
            'label' => 'Somtel (eDahab)',
            'own_balance_check' => true,
            // Balance screen: "<-eDahab Service- > Haadhaagagu Waa / Dollar: $0.87 / Shilling: 2,005,120 / …"
            'balance_code' => '*340*1#',
            'balance_formats' => [
                'Dollar: ${BALANCE}',
                'Hadhaagaaga waa : {BALANCE} Dollar',
                // *111# -> 1 -> 2 -> PIN: "Hadhaagaagu waa:  0.37 Dollar. Lacagta kaa xaniban : $  0 …"
                'Hadhaagaagu waa: {BALANCE} Dollar',
            ],
            'min_transfer' => '0.10',
            // Steps filled in when the admin picks Short or Long (then editable).
            'balance_presets' => [
                'short' => [['type' => 'dial', 'value' => '*340*1#'], ['type' => 'pin1', 'value' => '']],
                'long' => [
                    ['type' => 'dial', 'value' => '*111#'],
                    ['type' => 'input', 'value' => '1'],
                    ['type' => 'input', 'value' => '2'],
                    ['type' => 'pin1', 'value' => ''],
                ],
            ],
            'sms_channels' => [
                [
                    // One channel for both eDahab senders; the first format that matches gives the
                    // Dollar {AMOUNT}. Somali and English wordings, Shilling-first and Dollar-first.
                    'sender' => 'eDahab-USD, eDahab-SHL',
                    'format' => implode(chr(10), [
                        'Tix: EF{ANY}Waxaad lacag dhan {ANY} Shilling oo u dhiganta {AMOUNT} Dollar u sarriftay {ANY}. Hadhaagaaga waa : {BALANCE} Shilling',
                        'Tix: EF{ANY}Waxaad lacag dhan {AMOUNT} Dollar oo u dhiganta {ANY} Shilling u sarriftay {ANY}. Hadhaagaaga waa : {BALANCE} Dollar',
                        'Txn Id: EF{ANY}You have exchanged {ANY} Shilling equal to {AMOUNT} Dollar to {ANY} balance is : {BALANCE} Shilling',
                        'Txn Id: EF{ANY}You have exchanged {AMOUNT} Dollar equal to {ANY} Shilling to {ANY} balance is : {BALANCE} Dollar',
                    ]),
                    'currency' => 'USD',
                ],
            ],
        ],
    ],
];
