// Normalise only prose paragraphs. Keep title pages, captions and lists as authored.
function prepareHorizontalProse(body) {
    var doc = body.ownerDocument;
    var paragraphs = body.querySelectorAll('p:not(.book, .by, .name, nav p, figure p, figcaption p, [role="heading"])');
    for (var p of paragraphs) {
        var walker = doc.createTreeWalker(p, NodeFilter.SHOW_TEXT);
        var first = null, whitespace = [];
        for (var n; (n = walker.nextNode()); ) {
            if (!n.parentElement || n.parentElement.closest('rt,rp,script,style')) continue;
            var stripped = n.data.replace(/^[\s\u3000]+/, '');
            if (stripped !== n.data) whitespace.push([n, stripped]);
            if (stripped.length) { first = n; break; }
        }
        if (!first) continue; // blank lines or image-only paragraphs
        for (var entry of whitespace) entry[0].data = entry[1];
        var dialogue = /^[「『“"]/.test(first.data);
        p.style.setProperty('text-indent', dialogue ? '0' : '1em', 'important');
        p.style.setProperty('text-align', 'justify', 'important');
        p.style.setProperty('text-align-last', 'start', 'important');
        p.style.setProperty('line-break', 'strict', 'important');
    }
}

// Offsets count readable Unicode characters, not HTML, ruby readings or whitespace.
function makeTextAnchors(body) {
    var doc = body.ownerDocument, items = [], ordinal = 0;
    var walker = doc.createTreeWalker(body, NodeFilter.SHOW_TEXT);
    var whitespace = /[\s\x1c-\x1f]|\uFEFF/;
    function skipped(element) {
        if (element.closest('rt,rp,script,style,template,head,noscript')) return true;
        var a = element.closest('a');
        if (!a) return false;
        var frag = (a.getAttribute('href') || '').split('#')[1] || '';
        return /noteref/i.test(a.getAttribute('epub:type') || '') ||
            /doc-noteref/i.test(a.getAttribute('role') || '') ||
            /^(chushaku|chu[_-]|fn[_0-9-]|footnote|endnote|note[_-]|noteref|rfn[_-]|nt[_-])/i.test(frag);
    }
    for (var node; (node = walker.nextNode()); ) {
        if (!node.parentElement || skipped(node.parentElement)) continue;
        var positions = [], at = 0;
        for (var ch of node.data) {
            if (!whitespace.test(ch)) positions.push(at);
            at += ch.length;
        }
        if (!positions.length) continue;
        items.push({node: node, starts: positions, offset: ordinal});
        ordinal += positions.length;
    }
    function locate(offset) {
        if (offset < 0 || offset >= ordinal) return null;
        var lo = 0, hi = items.length;
        while (lo + 1 < hi) {
            var mid = (lo + hi) >> 1;
            if (items[mid].offset <= offset) lo = mid;
            else hi = mid;
        }
        return { item: items[lo], i: offset - items[lo].offset };
    }
    var range = doc.createRange();
    function rect(item, i) {
        if (!item) return null;
        var at = item.starts[i];
        range.setStart(item.node, at);
        range.setEnd(item.node, at + (item.node.data.codePointAt(at) > 65535 ? 2 : 1));
        return range.getClientRects()[0] || null;
    }
    function anchorRect(offset) {
        var anchor = locate(offset);
        return anchor ? rect(anchor.item, anchor.i) : null;
    }
    function breakBefore(offset) {
        var anchor = locate(offset);
        if (offset <= 0 || !anchor) return null;
        var start = anchor.item.node;
        var top = start;
        while (top.parentNode !== body) top = top.parentNode;
        var original = top.cloneNode(true);
        var para = start.parentElement.closest('p');
        var midParagraph = false;
        if (para) {
            var leading = doc.createRange();
            leading.selectNodeContents(para);
            leading.setEnd(start, anchor.item.starts[anchor.i]);
            midParagraph = /\S/.test(leading.toString());
            if (midParagraph) para.setAttribute('data-jpnepub-split', '');
        }
        var continuation = doc.createRange();
        continuation.setStart(start, anchor.item.starts[anchor.i]);
        continuation.setEndAfter(top);
        var tail = continuation.extractContents();
        var newRoot = tail.firstElementChild;
        if (!newRoot || newRoot !== tail.firstChild || tail.childNodes.length !== 1) {
            newRoot = doc.createElement('div');
            newRoot.appendChild(tail);
            tail.appendChild(newRoot);
        }
        newRoot.style.setProperty('break-before', 'column', 'important');
        if (midParagraph) {
            var continued = newRoot.matches('[data-jpnepub-split]') ? newRoot :
                newRoot.querySelector('[data-jpnepub-split]');
            para.removeAttribute('data-jpnepub-split');
            if (continued) {
                continued.removeAttribute('data-jpnepub-split');
                continued.style.setProperty('text-indent', '0', 'important');
            }
        }
        body.insertBefore(tail, top.nextSibling);
        return {
            root: newRoot,
            undo: function() {
                newRoot.remove();
                top.replaceWith(original);
            }
        };
    }
    function firstOnPage(width, leftEdge, minimum) {
        // In a horizontal CSS multi-column page the final character in a run
        // tells us whether the run reaches this leaf's text area; then bisect
        // that run. The TOC or code on the preceding leaf can cross the seam,
        // so a partial glyph in the gutter isn't the next leaf's first text.
        for (var item of items) {
            if (item.offset + item.starts.length <= minimum) continue;
            var last = rect(item, item.starts.length - 1);
            if (!last || last.left < leftEdge - .25) continue;
            var lo = Math.max(0, minimum - item.offset), hi = item.starts.length - 1;
            while (lo < hi) {
                var mid = (lo + hi) >> 1;
                var box = rect(item, mid);
                if (box && box.left >= leftEdge - .25) hi = mid;
                else lo = mid + 1;
            }
            var first = rect(item, lo);
            if (first && first.left >= width) return -1;
            if (first && first.left >= leftEdge - .25) return item.offset + lo;
        }
        return -1;
    }
    return {anchorRect: anchorRect, breakBefore: breakBefore, firstOnPage: firstOnPage};
}
