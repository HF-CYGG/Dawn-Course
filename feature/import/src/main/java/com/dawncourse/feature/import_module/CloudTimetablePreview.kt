package com.dawncourse.feature.import_module

/** 只在本机投影中标记正文已被移除的隐私表头。 */
internal const val PRIVATE_HEADER_ATTRIBUTE = "data-dawn-private-header"

/** 标记本机投影因单行单元格数量上限而丢失列结构。 */
internal const val TRUNCATED_TABLE_LAYOUT_ATTRIBUTE = "data-dawn-truncated-layout"
internal const val TABLE_CELL_LIMIT = 16

/** 同一 WebView 文档上的可见课表投影与已确认的 VPN 标志。 */
internal data class CloudTimetablePreview(val html: String, val isWebVpn: Boolean?)

/** 从正在渲染的页面采集课表投影，以浏览器计算样式判定隐藏内容。 */
internal val cloudVisibleTimetableScript = """
(function () {
    try {
        var output = document.createElement('div');
        var chars = 0, tableCount = 0, visited = 0;
        var excluded = /^(SCRIPT|STYLE|INPUT|TEXTAREA|SELECT|BUTTON|DATALIST|NOSCRIPT|TEMPLATE|OBJECT|EMBED|SVG|MATH|CANVAS|VIDEO|AUDIO|IMG)$/;
        var privateMarker = new RegExp(${org.json.JSONObject.quote(privateDomMarker.pattern)}, 'i');
        var identityLabel = new RegExp('^(?:' + ${org.json.JSONObject.quote(DiagnosticHtmlSanitizer.identityLabel.pattern)} + ')$', 'i');
        function hasPrivateMarker(element) {
            return privateMarker.test([element.id, element.getAttribute('class'), element.getAttribute('name')].join(' '));
        }
        function visible(element) {
            if (element.hidden || String(element.getAttribute('aria-hidden')).toLowerCase() === 'true' || excluded.test(element.tagName) || hasPrivateMarker(element)) return false;
            if (element.tagName === 'FORM' && element.querySelector('input[type=password]')) return false;
            var style = element.ownerDocument.defaultView.getComputedStyle(element);
            return style.display !== 'none' && style.visibility !== 'hidden' && style.visibility !== 'collapse' &&
                style.contentVisibility !== 'hidden' && Number(style.opacity) > 0 &&
                !/^rect\(0px,\s*0px,\s*0px,\s*0px\)$/.test(style.clip) && style.clipPath !== 'inset(50%)';
        }
        function visiblePath(element) {
            for (var node = element; node; node = node.parentElement) {
                if (!visible(node)) return false;
            }
            return true;
        }
        function visibleText(node, remaining, depth, heading) {
            if (remaining <= 0 || depth > 36 || ++visited > 20000) return '';
            if (node.nodeType === 3) return node.nodeValue.slice(0, remaining);
            if (node.nodeType !== 1 || /^(TABLE|IFRAME|FRAME)$/.test(node.tagName)) return '';
            if (heading && hasPrivateMarker(node)) heading.setAttribute('$PRIVATE_HEADER_ATTRIBUTE', '1');
            if (!visible(node)) return '';
            var style = node.ownerDocument.defaultView.getComputedStyle(node);
            if (style.fontSize === '0px' || /^(transparent|rgba\([^,]*,[^,]*,[^,]*,\s*0\))$/.test(style.color)) return '';
            if (node.tagName === 'BR') return '\n';
            var value = '';
            for (var child = node.firstChild; child && value.length < remaining; child = child.nextSibling) {
                value += visibleText(child, remaining - value.length, depth + 1, heading);
            }
            return /^(DIV|P|LI)$/.test(node.tagName) && value && value.length < remaining ? value + '\n' : value;
        }
        function collect(doc, depth) {
            if (depth > 2 || !doc || !doc.defaultView) return;
            var tables = doc.querySelectorAll('table');
            for (var i = 0; i < tables.length && tableCount < 24 && chars < 31500; i++) {
                var table = tables[i];
                if (!visiblePath(table) || (table.parentElement && table.parentElement.closest('table'))) continue;
                tableCount++;
                var projected = document.createElement('table');
                if (/kbgrid|kbtable|timetable|schedule/i.test(table.id + ' ' + table.className)) {
                    projected.id = 'dawn-timetable';
                }
                var sourceSection = null, targetSection = null;
                for (var j = 0; j < table.rows.length && j < 100 && chars < 31500; j++) {
                    var row = table.rows[j];
                    var visibleRow = visiblePath(row);
                    var section = row.parentElement;
                    var targetRow = document.createElement('tr');
                    if (row.cells.length > $TABLE_CELL_LIMIT) projected.setAttribute('$TRUNCATED_TABLE_LAYOUT_ATTRIBUTE', '1');
                    // 隐藏格和行仍参与表格定位，本机投影保留空白占位和原跨度。
                    for (var k = 0; k < row.cells.length && k < $TABLE_CELL_LIMIT; k++) {
                        var cell = row.cells[k];
                        var target = document.createElement(cell.tagName === 'TH' ? 'th' : 'td');
                        if (cell.rowSpan !== 1) target.rowSpan = cell.rowSpan;
                        if (cell.colSpan > 1) target.colSpan = cell.colSpan;
                        var scope = String(cell.getAttribute('scope') || '').trim().toLowerCase();
                        if (cell.tagName === 'TH' && /^(col|colgroup|row|rowgroup)$/.test(scope)) target.setAttribute('scope', scope);
                        var heading = section.tagName === 'THEAD' || cell.tagName === 'TH' ? target : null;
                        if (visibleRow) target.textContent = visibleText(cell, 600, 0, heading).trim();
                        if (!target.textContent && ((heading && hasPrivateMarker(cell)) ||
                            identityLabel.test(cell.textContent.trim().slice(0, 128)))) {
                            target.setAttribute('$PRIVATE_HEADER_ATTRIBUTE', '1');
                        }
                        targetRow.appendChild(target);
                    }
                    var length = targetRow.outerHTML.length;
                    if (chars + length > 31500) break;
                    chars += length;
                    // 保留行分组，让本机清洗能区分列标题与普通的横向键值对。
                    if (section !== sourceSection) {
                        sourceSection = section;
                        targetSection = document.createElement(
                            section.tagName === 'THEAD' ? 'thead' : section.tagName === 'TFOOT' ? 'tfoot' : 'tbody'
                        );
                        projected.appendChild(targetSection);
                    }
                    targetSection.appendChild(targetRow);
                }
                if (projected.textContent.trim()) output.appendChild(projected);
            }
            var frames = doc.querySelectorAll('iframe,frame');
            for (var f = 0; f < frames.length && f < 8 && chars < 31500; f++) {
                try { if (visiblePath(frames[f])) collect(frames[f].contentDocument, depth + 1); } catch (ignored) {}
            }
        }
        collect(document, 0);
        return output.innerHTML;
    } catch (ignored) {
        return '';
    }
})();
""".trimIndent()
