/* 纯逻辑：配置解析、时段解析/序列化（app 与 node 测试共用） */
(function (global) {
    'use strict';

    function parseConf(text) {
        var out = {};
        if (!text) return out;
        var lines = String(text).split(/\r?\n/);
        for (var i = 0; i < lines.length; i++) {
            var line = lines[i];
            var eq = line.indexOf('=');
            if (eq <= 0) continue;
            var k = line.slice(0, eq).trim();
            if (!k || k.charAt(0) === '#') continue;
            var v = line.slice(eq + 1).trim();
            if (v.length >= 2 && v.charAt(0) === '"' && v.charAt(v.length - 1) === '"') {
                v = v.slice(1, -1);
            }
            out[k] = v;
        }
        return out;
    }

    function isTime(t) {
        return /^([01]\d|2[0-3]):[0-5]\d$/.test(String(t || ''));
    }

    function pad(t) {
        var p = String(t).split(':');
        var h = parseInt(p[0], 10);
        return (h < 10 ? '0' + h : '' + h) + ':' + p[1];
    }

    function slotsFromStr(str) {
        var list = [];
        if (!str) return list;
        var parts = String(str).split(/[,\s]+/);
        for (var i = 0; i < parts.length; i++) {
            var p = parts[i].trim();
            if (!p) continue;
            var m = p.match(/^(\d{1,2}:\d{2})(?:-(\d{1,2}:\d{2}))?$/);
            if (!m) continue;
            var s = pad(m[1]);
            var e = m[2] ? pad(m[2]) : '';
            if (!isTime(s)) continue;
            if (e && !isTime(e)) continue;
            list.push({ s: s, e: e, keep: !e });
        }
        return list;
    }

    function slotsToStr(list) {
        var out = [];
        for (var i = 0; i < (list || []).length; i++) {
            var it = list[i];
            if (!it || !isTime(it.s)) continue;
            if (it.keep) {
                out.push(it.s);
            } else if (isTime(it.e)) {
                out.push(it.s + '-' + it.e);
            }
        }
        return out.join(', ');
    }

    var api = {
        parseConf: parseConf,
        isTime: isTime,
        slotsFromStr: slotsFromStr,
        slotsToStr: slotsToStr
    };
    if (typeof module !== 'undefined' && module.exports) module.exports = api;
    global.HS = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
