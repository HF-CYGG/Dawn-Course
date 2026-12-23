// 通用入口只读取用户已打开的课表，保留内置解析器需要的表格结构和标识。
(function (observe, onFrameLimit) {
  try {
    const tables = [];
    const inert = document.createElement('template').content.ownerDocument;
    const omitted = new Set(['SCRIPT', 'STYLE', 'TEMPLATE', 'FORM', 'INPUT', 'SELECT', 'TEXTAREA', 'BUTTON',
      'IMG', 'IFRAME', 'FRAME', 'OBJECT', 'EMBED', 'SVG', 'NOSCRIPT']);
    const retained = ['class', 'id', 'title', 'rowspan', 'colspan'];
    const maxChars = 250000;
    let size = 0, sourceChars = 0, visited = 0;

    function visible(node, style, checkCssVisibility = true) {
      if (node.hidden || node.getAttribute('aria-hidden') === 'true' || style.display === 'none' ||
          (checkCssVisibility && (style.visibility === 'hidden' || style.visibility === 'collapse')) ||
          Number(style.opacity) <= 0 ||
          style.contentVisibility === 'hidden' || /^rect\(0px,\s*0px,\s*0px,\s*0px\)$/.test(style.clip) ||
          style.clipPath === 'inset(50%)') return false;
      const clippedX = /^(clip|hidden)$/.test(style.overflowX) && node.clientWidth === 0;
      const clippedY = /^(clip|hidden)$/.test(style.overflowY) && node.clientHeight === 0;
      return !(clippedX || clippedY) || !node.getClientRects().length;
    }

    // 在原文档检查祖先。屏幕下方或滚动容器里的后续行仍属于可见课表。
    function visiblePath(node) {
      const view = node.ownerDocument.defaultView;
      // iframe 的计算可见性已处理继承和显式覆盖，祖先仍可通过 display、opacity 或隐藏标记遮挡它。
      const frame = node.tagName === 'IFRAME' || node.tagName === 'FRAME';
      for (let part = node; part; part = part.parentElement) {
        if (!visible(part, view.getComputedStyle(part), !frame || part === node)) return false;
      }
      const rects = node.getClientRects();
      // 框架至少要有一个能绘制内容的盒子。屏幕之外的正面积内容仍可滚动查看。
      if (!frame) return rects.length !== 0;
      return node.clientWidth > 0 && node.clientHeight > 0 &&
        Array.from(rects).some(rect => rect.width > 0 && rect.height > 0);
    }

    function charge(length) {
      sourceChars += length;
      if (sourceChars > maxChars) throw new Error('oversized');
    }

    function shell(node, attributes) {
      const copy = inert.createElement(node.localName);
      for (const name of attributes) {
        const value = node.getAttribute(name);
        if (value !== null) {
          charge(value.length);
          copy.setAttribute(name, value);
        }
      }
      return copy;
    }

    // 隐藏的行或单元格可能仍占行列。只留占位和跨度，后续可见课节的列对齐保持原样。
    function emptySlot(node) {
      const spans = ['rowspan', 'colspan'];
      if (node.tagName === 'TD' || node.tagName === 'TH') return shell(node, spans);
      if (node.tagName !== 'TR') return null;
      const row = inert.createElement('tr');
      const view = node.ownerDocument.defaultView;
      for (const cell of node.cells) {
        if (view.getComputedStyle(cell).display !== 'none') row.appendChild(shell(cell, spans));
      }
      return row;
    }

    function project(node, view, depth) {
      if (++visited > 20000 || depth > 64) throw new Error('oversized');
      if (node.nodeType === 3) {
        charge(node.data.length);
        return inert.createTextNode(node.data);
      }
      if (node.nodeType !== 1 || omitted.has(node.tagName) ||
          node.namespaceURI !== 'http://www.w3.org/1999/xhtml') return null;
      const style = view.getComputedStyle(node);
      if (!visible(node, style)) return style.display === 'none' ? null : emptySlot(node);
      const copy = shell(node, retained);
      for (const child of node.childNodes) {
        const projected = project(child, view, depth + 1);
        if (projected) copy.appendChild(projected);
      }
      return copy;
    }

    function collect(doc, depth) {
      if (!doc?.body || !doc.defaultView || depth > 2) return;
      const projected = observe ? [] : null;
      for (const table of doc.querySelectorAll('table')) {
        if (table.parentElement?.closest('table') || !visiblePath(table)) continue;
        const copy = project(table, doc.defaultView, 0);
        if (!copy?.textContent.trim()) continue;
        const html = copy.outerHTML;
        size += html.length;
        if (size > maxChars || tables.length >= 24) throw new Error('oversized');
        tables.push(html);
        projected?.push(copy);
      }
      // 指纹只观察本次已接纳的投影，并与课表正文共用同一条框架可见性路径。
      observe?.(doc, projected);
      if (depth === 2 && !onFrameLimit) return;
      let frameCount = 0;
      for (const frame of doc.querySelectorAll('iframe,frame')) {
        if (!visiblePath(frame)) continue;
        const child = frame.contentDocument;
        if (!child) continue;
        // 上限之外只判断框架是否可访问，不读取其课表或页面信息。
        if (depth === 2 || frameCount === 8) {
          onFrameLimit?.();
          break;
        }
        collect(child, depth + 1);
        frameCount++;
      }
    }
    collect(document, 0);
    return tables.join('');
  } catch (_) {
    return '';
  }
})
