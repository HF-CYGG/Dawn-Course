'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const { validateDirectory, signDirectory, executeParser, previewDocument, courseColumns, identity } = require('./school-directory.cjs');

const fixtures = path.join(__dirname, 'fixtures');
const bytes = fs.readFileSync(path.resolve(__dirname, '../../../app/src/main/assets/school-directory/directory.json'));
const golden = JSON.parse(fs.readFileSync(path.join(fixtures, 'replay-expected.json'), 'utf8'));

test('目录保留首批八校顺序、校区身份和实际核验状态', () => {
    const { schools, adapters } = validateDirectory(bytes);
    assert.deepEqual(schools.map(school => school.name), [
        '泰山科技学院', '齐齐哈尔工程学院', '中国地质大学（武汉）', '中国石油大学（北京）',
        '闽南科技学院', '南昌航空大学科技学院', '宿州学院', '重庆城市科技学院',
    ]);
    for (const schoolId of [schools[2].id, schools[3].id]) {
        const choices = adapters.filter(item => item.schoolId === schoolId);
        assert.equal(new Set(choices.map(item => item.campus + '/' + item.studentType)).size, 4);
    }
    assert.equal(adapters.filter(item => item.status === 'verified').length, 0);
    assert(adapters.some(item => item.status === 'pending') && adapters.some(item => item.status === 'trial'));
    assert.deepEqual(adapters.filter(item => item.schoolId === schools[7].id && item.mode === 'web')
        .map(item => item.status), ['unavailable', 'unavailable']);
});

test('签名使用输入的精确 UTF-8 字节，篡改失败且非法字段不能签名', () => {
    const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
    const input = Buffer.concat([Buffer.from('\n'), bytes, Buffer.from('\n')]);
    const envelope = signDirectory(input, privateKey);
    const signature = Buffer.from(envelope.signature, 'base64');
    assert.equal(envelope.alg, 'rsa-sha256');
    assert.deepEqual(Buffer.from(envelope.payload, 'base64'), input);
    assert(crypto.verify('RSA-SHA256', input, publicKey, signature));
    assert(!crypto.verify('RSA-SHA256', bytes, publicKey, signature));
    assert.throws(() => signDirectory(Buffer.from('{"version":2,' + bytes.toString().trimStart().slice(1)), privateKey), /重复对象键/);
    const invalid = JSON.parse(bytes);
    invalid.adapters[0].sha256 = 'a'.repeat(64);
    assert.throws(() => signDirectory(Buffer.from(JSON.stringify(invalid)), privateKey), /固定标识/);
});

test('目录增量基线使用整数字面量，全量省略 baseRevision', () => {
    const catalog = JSON.parse(bytes);
    const nullBase = Buffer.from(JSON.stringify({ ...catalog, baseRevision: null }));
    assert.throws(() => validateDirectory(nullBase), /基线修订号/);
    assert.throws(() => signDirectory(nullBase, () => assert.fail('未通过校验时读取了密钥')), /基线修订号/);
    const delta = JSON.stringify({ ...catalog, baseRevision: 0 });
    assert.equal(validateDirectory(Buffer.from(delta)).baseRevision, 0);
    assert.throws(() => validateDirectory(Buffer.from(delta.replace('"baseRevision":0', '"baseRevision":0.0'))), /基线修订号/);
    assert(!Object.hasOwn(validateDirectory(bytes), 'baseRevision'));
});

test('目录 expiresAt 校验完整 UTC 时间和真实日历日期', () => {
    const catalog = JSON.parse(bytes);
    const withExpiry = expiresAt => Buffer.from(JSON.stringify({ ...catalog, expiresAt }));
    for (const value of [null, '2026-12-14', '2026-02-30T08:00:00Z', '2026-12-14T24:00:00Z', '2026-12-14T08:00:00Z\n']) {
        assert.throws(() => validateDirectory(withExpiry(value)), /过期时间/);
    }
    assert.throws(() => signDirectory(withExpiry('2026-12-14'), () => assert.fail('未通过校验时读取了密钥')), /过期时间/);
    assert.throws(() => signDirectory(withExpiry(null), () => assert.fail('未通过校验时读取了密钥')), /过期时间/);
    const instant = '2028-02-29T08:00:00.123456789Z';
    assert.equal(validateDirectory(withExpiry(instant)).expiresAt, instant);
});

for (const sample of golden.cases) {
    test('合成回放 ' + sample.file, () => {
        const content = fs.readFileSync(path.join(fixtures, sample.file), 'utf8');
        assert(content.includes(sample.term));
        assert.deepEqual(identity(executeParser(sample.provider, content).map(courseColumns)), identity(sample.expected));
    });
}

test('正方和强智回放分别保留同槽的不同教师', () => {
    const teachers = ['合成甲', '合成乙'];
    const blocks = teachers.map(teacher =>
        '<div class="timetable_con"><div class="title">合成同槽</div>' +
        '<span title="教师"></span><font>' + teacher + '</font>' +
        '<span title="节/周"></span><font>(1-2节) 1-3周</font></div>',
    ).join('');
    const html = '<table><tr><td id="1-1">' + blocks + '</td></tr></table>';
    for (const provider of ['zhengfang', 'qiangzhi']) {
        assert.deepEqual(executeParser(provider, html).map(course => course.teacher), teachers);
    }
});

test('空课表和零节次不会生成可导入课程', () => {
    assert.deepEqual(executeParser('zhengfang', '<table><tr><td></td></tr></table>'), []);
    const html = fs.readFileSync(path.join(fixtures, 'zhengfang-odd-weeks.html'), 'utf8').replaceAll('1-2节', '0-0节');
    assert.throws(() => executeParser('zhengfang', html), /无效周次、节次/);
});

test('本地预览仅输出转义后的解析列，原始 HTML 不进入浏览器', () => {
    const original = fs.readFileSync(path.join(fixtures, 'zhengfang-odd-weeks.html'), 'utf8');
    const preview = previewDocument('zhengfang', original + '<script>throw Error("未轮到原始样本执行")</script>');
    assert(preview.includes('合成排程甲') && preview.includes("default-src 'none'"));
    assert(!preview.includes('<script') && !preview.includes('未轮到原始样本执行'));
});
