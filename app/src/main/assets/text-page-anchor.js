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
        newRoot.style.setProperty('text-indent', '0', 'important');
        body.insertBefore(tail, top.nextSibling);
        return newRoot;
    }
    function firstOnPage(width) {
        // In a horizontal CSS multi-column page the final character in a run
        // tells us whether the run reaches this screen; then bisect that run.
        for (var item of items) {
            var last = rect(item, item.starts.length - 1);
            if (!last || last.right <= 0) continue;
            var lo = 0, hi = item.starts.length - 1;
            while (lo < hi) {
                var mid = (lo + hi) >> 1;
                var box = rect(item, mid);
                if (box && box.right > 0) hi = mid;
                else lo = mid + 1;
            }
            var first = rect(item, lo);
            if (first && first.left >= width) return -1;
            if (first && first.right > 0) return item.offset + lo;
        }
        return -1;
    }
    return {anchorRect: anchorRect, breakBefore: breakBefore, firstOnPage: firstOnPage};
}
