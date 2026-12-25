'use strict';
/* 面板纯逻辑测试（node）: 配置解析 / 时段解析与序列化 */
const path = require('path');
const HS = require(path.join(__dirname, '..', 'assets', 'logic.js'));

let pass = 0, fail = 0;
function eq(name, want, got) {
    const a = JSON.stringify(want), b = JSON.stringify(got);
    if (a === b) { pass++; console.log('ok   ' + name); }
    else { fail++; console.log('FAIL ' + name + ' (期望 ' + a + ', 实际 ' + b + ')'); }
}

eq('parseConf 基本', { SSID: 'MyAP', PASS: '12345678', BAND: '', DATA_ENABLE: '1' },
    HS.parseConf('SSID=MyAP\nPASS=12345678\n# 注释\nBAND=\nDATA_ENABLE=1\n'));
eq('parseConf 值含等号', 'a=b=c', HS.parseConf('PASS=a=b=c\n').PASS);
eq('parseConf 去引号', 'quoted', HS.parseConf('SSID="quoted"\n').SSID);
eq('parseConf 去 CR', 'x', HS.parseConf('SSID=x\r\n').SSID);
eq('parseConf 空', {}, HS.parseConf(''));
eq('parseConf null', {}, HS.parseConf(null));

eq('isTime 正常', true, HS.isTime('08:00'));
eq('isTime 23:59', true, HS.isTime('23:59'));
eq('isTime 24:00', false, HS.isTime('24:00'));
eq('isTime 8:00', false, HS.isTime('8:00'));
eq('isTime 08:60', false, HS.isTime('08:60'));
eq('isTime 空', false, HS.isTime(''));

eq('slotsFromStr 三种写法', [
    { s: '08:00', e: '12:00', keep: false },
    { s: '22:30', e: '07:00', keep: false },
    { s: '13:00', e: '', keep: true }
], HS.slotsFromStr('08:00-12:00, 22:30-07:00, 13:00'));
eq('slotsFromStr 补零', [{ s: '08:05', e: '09:07', keep: false }], HS.slotsFromStr('8:05-9:07'));
eq('slotsFromStr 容错', [{ s: '08:00', e: '12:00', keep: false }],
    HS.slotsFromStr('garbage, 08:00-12:00, 25:00-26:00'));
eq('slotsFromStr 空', [], HS.slotsFromStr(''));
eq('slotsToStr 往返', '08:00-12:00, 22:30-07:00, 13:00',
    HS.slotsToStr(HS.slotsFromStr('08:00-12:00, 22:30-07:00, 13:00')));
eq('slotsToStr 空数组', '', HS.slotsToStr([]));
eq('slotsToStr 跳过无效', '08:00', HS.slotsToStr([{ s: '08:00', e: '', keep: true }, { s: 'bad', e: 'x' }]));

console.log('\nJS logic.test: PASS=' + pass + ' FAIL=' + fail);
process.exit(fail > 0 ? 1 : 0);
