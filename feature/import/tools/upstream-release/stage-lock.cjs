'use strict';

const assert = require('node:assert/strict');
const { randomUUID } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { readDocument } = require('./schema.cjs');

const gateName = '.upstream-release.lock';
const holderName = 'holder.json';
const tokenPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

function readHolder(gate) {
    assert(fs.lstatSync(gate).isDirectory(), '暂存锁没有可核实的持有者');
    const file = path.join(gate, holderName);
    // 通过单一文件描述符原子校验普通文件及上限，避免 lstat 后再读取的竞态窗口。
    const openFlags = fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0);
    const fd = fs.openSync(file, openFlags);
    let raw;
    try {
        const stat = fs.fstatSync(fd);
        assert(stat.isFile() && stat.size <= 256, '暂存锁的持有者记录无效');
        const buffer = Buffer.alloc(257);
        let count = 0;
        while (count <= 256) {
            const read = fs.readSync(fd, buffer, count, buffer.length - count, null);
            if (!read) break;
            count += read;
        }
        assert(count <= 256, '暂存锁的持有者记录无效');
        raw = buffer.subarray(0, count);
    } finally {
        fs.closeSync(fd);
    }
    const holder = readDocument(raw);
    assert(Object.keys(holder).length === 2 && Number.isSafeInteger(holder.pid) && holder.pid > 0 && holder.pid <= 2147483647 &&
        typeof holder.token === 'string' && tokenPattern.test(holder.token), '暂存锁的持有者记录无效');
    return holder;
}

function isGone(pid) {
    try {
        process.kill(pid, 0);
        return false;
    } catch (error) {
        // PID 复用、无权限或无法判断时，一律保留锁。
        return error.code === 'ESRCH';
    }
}

function removeOwnedHolder(directory) {
    fs.unlinkSync(path.join(directory, holderName));
    fs.rmdirSync(directory);
}

function recoverAbandonedGate(out, gate) {
    let holder;
    try {
        holder = readHolder(gate);
    } catch (error) {
        if (error.code === 'ENOENT' && !fs.existsSync(gate)) return;
        throw error;
    }
    assert(isGone(holder.pid), '暂存锁仍由存活或无法核实的进程持有');
    // 同一持有者只允许归档一次，保留的非空目录使晚到的竞争者无法移动新锁。
    const abandoned = path.join(out, `.upstream-abandoned-${holder.token}`);
    try {
        fs.renameSync(gate, abandoned);
    } catch (error) {
        if (!fs.existsSync(abandoned) && error.code !== 'ENOENT') throw error;
    }
}

/** 目录锁在同一暂存树内原子出现，死锁归档保留用于排除并发恢复的竞争。 */
function withStageLock(out, action) {
    fs.mkdirSync(out, { recursive: true });
    const gate = path.join(out, gateName);
    const staging = fs.mkdtempSync(path.join(out, '.upstream-lock-'));
    const owner = { pid: process.pid, token: randomUUID() };
    let acquired = false;
    try {
        fs.writeFileSync(path.join(staging, holderName), JSON.stringify(owner), { flag: 'wx', flush: true });
        for (let attempt = 0; attempt < 2; attempt += 1) {
            if (fs.lstatSync(gate, { throwIfNoEntry: false })) recoverAbandonedGate(out, gate);
            try {
                fs.renameSync(staging, gate);
                acquired = true;
                break;
            } catch (error) {
                if (!['ENOTEMPTY', 'EEXIST', 'EPERM', 'EACCES'].includes(error.code)) throw error;
            }
        }
        assert(acquired, '暂存目录正在被另一进程接管');
        return action();
    } finally {
        // 持有者目录始终非空，释放时先原子移走，再清理仅本进程创建的记录。
        if (acquired) fs.renameSync(gate, staging);
        const holderFile = path.join(staging, holderName);
        if (fs.existsSync(holderFile)) removeOwnedHolder(staging);
        else if (fs.existsSync(staging)) fs.rmdirSync(staging);
    }
}

module.exports = { withStageLock };
