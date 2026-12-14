'use strict';

// 与 APK 的 SchoolCatalogRecipeValidation 和 PilotCapturePolicy 使用同一批准契约。
const pilots = Object.freeze({
    CUG_01: {
        ids: ['cug-nanwangshan-ug', 'cug-weilaicheng-ug'],
        schoolId: 'china-university-of-geosciences-wuhan', provider: 'zhengfang', system: 'ZF',
        filename: 'cug-01.js', loginOrigins: ['https://i.cug.edu.cn', 'https://sfrz.cug.edu.cn', 'https://jwgl.cug.edu.cn'],
        prefix: '/jwglxt', kind: 'cug-undergrad', origin: 'https://jwgl.cug.edu.cn', termEvidence: 'cug-result-term',
        requests: [
            { id: 'terms', method: 'GET', path: '/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html' },
            { id: 'courses', method: 'POST', path: '/jwglxt/kbcx/xskbcx_cxXsgrkb.html' },
            { id: 'calendar', method: 'POST', path: '/jwglxt/kbcx/xskbcxZccx_cxZcByXnxq.html' },
        ],
    },
    MKU_01: {
        ids: ['mku-web'], schoolId: 'minnan-university-of-science-and-technology', provider: 'qiangzhi',
        system: 'QIANGZHI', filename: 'mku-01.js', loginOrigins: ['https://jwgl.mku.edu.cn'],
        prefix: '/jsxsd', kind: 'mku-timetable', origin: 'https://jwgl.mku.edu.cn', termEvidence: 'mku-result-selected',
        requests: [
            { id: 'terms', method: 'GET', path: '/jsxsd/xskb/xskb_list.do' },
            { id: 'courses', method: 'GET', path: '/jsxsd/xskb/xskb_list.do' },
            { id: 'weeks', method: 'GET', path: '/jsxsd/xskb/jxzlzc_xnxq_ajax' },
            { id: 'calendar', method: 'GET', path: '/jsxsd/framework/xsMainV.htmlx' },
        ],
    },
});

/** 现行 registry 使用的学校脚本轨道。 */
function scriptKey(pilot) {
    return `parser/parsers/${pilot.filename}/school/${pilot.schoolId}`;
}

module.exports = { pilots, scriptKey };
