'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { test } = require('node:test');

const sourceGuard = path.join(__dirname, 'parser_asset_drift.test.cjs');
const pairs = [
    ['feature/import/src/main/assets/parsers/common_parser_utils.js', 'server/html/scripts/parsers/common_parser_utils.js'],
    ['feature/import/src/main/assets/parsers/zhengfang.js', 'server/html/scripts/parsers/zhengfang.js'],
    ['feature/import/src/main/assets/parsers/qiangzhi.js', 'server/html/scripts/parsers/qiangzhi.js'],
    ['feature/import/src/main/assets/parsers/kingosoft.js', 'server/html/scripts/parsers/kingosoft.js'],
    ['app/src/main/assets/runtime/script_host.js', 'server/html/scripts/runtime/script_host.js'],
];

function runGuard(prepare) {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), 'dawn-parser-drift-'));
    try {
        const guard = path.join(root, 'feature/import/src/test/js/parser_asset_drift.test.cjs');
        fs.mkdirSync(path.dirname(guard), { recursive: true });
        fs.copyFileSync(sourceGuard, guard);
        prepare(root);
        return spawnSync(process.execPath, [guard], { encoding: 'utf8' });
    } finally {
        fs.rmSync(root, { recursive: true, force: true });
    }
}

function write(root, relative, content) {
    const file = path.join(root, relative);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, content);
}

test('zero comparisons fail when both trees are absent', () => {
    const result = runGuard(() => {});
    assert.notEqual(result.status, 0, result.stdout + result.stderr);
    assert.match(result.stderr, /0\/5/);
});

test('a missing counterpart fails even when four pairs match', () => {
    const result = runGuard((root) => {
        for (const [app, server] of pairs) {
            write(root, app, 'same\n');
            if (server !== pairs[4][1]) write(root, server, 'same\n');
        }
    });
    assert.notEqual(result.status, 0, result.stdout + result.stderr);
    assert.match(result.stderr, /runtime\/script_host\.js/);
    assert.match(result.stderr, /4\/5/);
});

test('content drift fails after comparing all five pairs', () => {
    const result = runGuard((root) => {
        for (const [app, server] of pairs) {
            write(root, app, 'same\n');
            write(root, server, server === pairs[1][1] ? 'different\n' : 'same\n');
        }
    });
    assert.notEqual(result.status, 0, result.stdout + result.stderr);
    assert.match(result.stderr, /parsers\/zhengfang\.js/);
    assert.match(result.stderr, /5\/5/);
});

test('all five matching pairs succeed, including CRLF normalization', () => {
    const result = runGuard((root) => {
        for (const [app, server] of pairs) {
            write(root, app, 'same\r\n');
            write(root, server, 'same\n');
        }
    });
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.match(result.stdout, /5\/5/);
});
