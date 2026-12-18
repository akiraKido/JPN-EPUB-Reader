// Return a small surrounding text sample and the UTF-16 offset actually touched.
// This runs on demand, not during layout or whenever the user turns a page.
window.JpnEpubWordLookup = function(x, y) {
    var caret = document.caretRangeFromPoint(x, y);
    if (!caret || caret.startContainer.nodeType !== Node.TEXT_NODE) return null;
    var node = caret.startContainer, parent = node.parentElement;
    var skip = 'rt,rp,script,style,svg,template,[aria-hidden="true"]';
    if (!parent || parent.closest(skip)) return null;

    var start = caret.startOffset;
    var range = document.createRange();
    function hit(at) {
        if (at < 0 || at >= node.length) return false;
        if (node.data.charCodeAt(at) >= 0xDC00 && node.data.charCodeAt(at) <= 0xDFFF) return false;
        range.setStart(node, at);
        range.setEnd(node, at + (node.data.codePointAt(at) > 0xffff ? 2 : 1));
        return Array.from(range.getClientRects()).some(function(r) {
            return r.width > 0 && r.height > 0 && r.left <= x && x <= r.right && r.top <= y && y <= r.bottom;
        });
    }
    if (!hit(start)) {
        start--;
        if (node.data.charCodeAt(start) >= 0xDC00 && node.data.charCodeAt(start) <= 0xDFFF) start--;
        if (!hit(start)) return null; // A nearest caret in a blank margin is not a word.
    }

    // Follow inline markup (including ruby bases), but don't join paragraphs.
    var block = parent.closest('p,li,dt,dd,td,th,h1,h2,h3,h4,h5,h6,div,pre,blockquote,figcaption') || parent;
    var walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, {
        acceptNode: function(n) {
            return n.parentElement.closest(skip) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT;
        }
    });
    var before = node.data.slice(Math.max(0, start - 96), start);
    var after = node.data.slice(start, start + 96);
    walker.currentNode = node;
    for (var prev; before.length < 96 && (prev = walker.previousNode()); ) {
        before = prev.data.slice(-(96 - before.length)) + before;
    }
    walker.currentNode = node;
    for (var next; after.length < 96 && (next = walker.nextNode()); ) {
        after += next.data.slice(0, 96 - after.length);
    }
    return [before + after, before.length];
};
