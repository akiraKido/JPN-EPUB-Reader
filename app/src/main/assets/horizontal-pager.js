// Horizontal spreads keep the active leaf on the right. The left leaf is its
// predecessor in the book's left-to-right reading order.
function setupHorizontalPager(options) {
    var html = document.documentElement, body = document.body;
    if (!body) return;
    var chapterStyle = document.getElementById('jpnepub-font-fallback');
    var report = function(page, total, textOffset, leaves) {
        JpnEpubBridge.onPage(options.generation, page, total, textOffset, leaves);
    };
    if (chapterStyle && chapterStyle.dataset.fixedPage === 'true') {
        window.JpnEpubPager = {
            next: function() { JpnEpubBridge.nextChapter(); },
            prev: function() { JpnEpubBridge.prevChapter(); }
        };
        report(0, 1, -1, 1);
        return;
    }

    var scroller = document.scrollingElement || html;
    var clientW = 0, clientH = 0, pitch = 0, leaves = 1, leadingLeaf = 0, textInset = 0, zoom = 1;
    var coverW = options.coverW, coverH = options.coverH;
    function important(el, name, val) { el.style.setProperty(name, val, 'important'); }
    function size(el, name, val) { important(el, name, val + 'px'); }
    function gutter(w) { return Math.min(24, Math.max(16, Math.round(w * .04)), Math.floor(w / 4)); }

    prepareHorizontalProse(body);
    for (var name of ['margin', 'padding']) important(html, name, '0');
    important(html, 'overflow', 'hidden');
    important(html, 'direction', 'ltr');
    important(body, 'margin', '0');
    important(body, 'box-sizing', 'border-box');
    important(body, 'position', 'relative');
    important(body, 'overflow', 'visible');
    important(body, 'direction', 'ltr');
    important(body, 'column-fill', 'auto');
    important(body, 'overflow-wrap', 'anywhere');
    var anchors = makeTextAnchors(body);
    var breakAt = options.breakAt;
    var split = breakAt > 0 ? anchors.breakBefore(breakAt) : null;
    if (split) anchors = makeTextAnchors(body);
    var forced = Boolean(split && (options.resumeText < 0 || options.resumeText >= breakAt));

    // Extend the scroll range by the trailing padding, without generating a
    // flow column. Range measurement below excludes this invisible track.
    var spacer = document.createElement('span');
    spacer.setAttribute('aria-hidden', 'true');
    spacer.style.cssText = 'position:absolute!important;top:0!important;width:1px!important;height:1px!important;pointer-events:none!important;';
    body.appendChild(spacer);

    var crease = document.createElement('div');
    crease.setAttribute('aria-hidden', 'true');
    crease.style.cssText = 'position:fixed;top:0;bottom:0;left:50%;width:24px;transform:translateX(-50%);pointer-events:none;z-index:5;display:none;';
    crease.style.background =
        'linear-gradient(to right,transparent,var(--jpnepub-spine-shadow, rgba(56,41,29,.19)),transparent)';
    html.appendChild(crease);

    function configure() {
        var w = html.clientWidth || window.innerWidth;
        var h = html.clientHeight || window.innerHeight;
        var wide = w >= 600 && ((h >= 460 && w >= h * .82) || w >= h * 1.2);
        var nextLeaves = window.JpnEpubLandscape === true && wide ? 2 : 1;
        if ((w === clientW && h === clientH && leaves === nextLeaves) || w < 1 || h < 1) return false;
        clientW = w;
        clientH = h;
        leaves = nextLeaves;
        pitch = w / leaves;
        leadingLeaf = leaves === 2 ? pitch : 0;
        if (leaves === 1 && w >= 240 && w <= 560 && h >= 400 && w < h * .8) {
            coverW = w;
            coverH = h;
            JpnEpubBridge.onCoverViewport(options.generation, w, h);
        }
        var measuredCover = leaves === 2 && coverW > 0 && coverH > 0;
        var leafW = measuredCover ? coverW : pitch;
        var leafH = measuredCover ? coverH : h;
        zoom = Math.min(pitch / leafW, h / leafH);
        var columnW = Math.max(1, leafW - 2 * gutter(leafW));
        var columnGap = Math.max(0, pitch / zoom - columnW);
        textInset = columnGap * zoom / 2;
        size(html, 'width', w);
        size(html, 'height', h);
        important(body, 'zoom', String(zoom));
        size(body, 'width', w / zoom);
        size(body, 'height', leafH);
        size(body, 'left', leadingLeaf / zoom);
        size(body, 'top', Math.max(0, (h / zoom - leafH) / 2));
        size(body, 'padding-left', columnGap / 2);
        size(body, 'padding-right', columnGap / 2);
        size(body, 'column-gap', columnGap);
        size(body, 'column-width', columnW);
        important(body, 'column-count', String(leaves));
        crease.style.display = leaves === 2 ? 'block' : 'none';
        return true;
    }
    function setForced(value) {
        forced = value;
        if (split) important(split.root, 'break-before', value ? 'column' : 'auto');
    }
    function pinText(offset) {
        // Replace, rather than accumulate, any temporary page boundary.
        if (split && breakAt !== offset) {
            split.undo();
            split = null;
            anchors = makeTextAnchors(body);
        }
        if (!split && offset > 0) {
            split = anchors.breakBefore(offset);
            if (!split) return false;
            anchors = makeTextAnchors(body);
        }
        breakAt = offset;
        setForced(Boolean(split));
        return true;
    }
    function totalPages() {
        var range = document.createRange();
        range.setStart(body, 0);
        range.setEndBefore(spacer);
        var right = range.getBoundingClientRect().right + scroller.scrollLeft - leadingLeaf;
        var total = Math.max(1, Math.ceil((right - .5) / pitch));
        size(spacer, 'left', Math.max(0, total * pitch / zoom - 1));
        return total;
    }
    function columnAt(offset, total, fallback) {
        var at = offset >= 0 ? anchors.anchorRect(offset) : null;
        return at ? Math.max(0, Math.min(total - 1,
            Math.floor((at.left + scroller.scrollLeft - leadingLeaf + .25) / pitch))) : fallback;
    }
    setForced(forced);
    configure();

    function afterLayout() {
        if (pitch < 1) {
            configure();
            requestAnimationFrame(afterLayout);
            return;
        }
        var total = totalPages();
        var initial = options.fromEnd ? total - 1 : columnAt(options.resumeText, total,
            Math.max(0, Math.min(total - 1, Math.round((total - 1) * options.fraction))));
        if (options.fragment) {
            var target = document.getElementById(options.fragment) ||
                Array.from(document.getElementsByName(options.fragment)).find(function(el) {
                    return el.tagName.toLowerCase() === 'a';
                });
            var rect = target && target.getClientRects()[0];
            if (rect) initial = Math.max(0, Math.min(total - 1,
                Math.floor((rect.left + scroller.scrollLeft - leadingLeaf + .25) / pitch)));
        }
        var fontFrame = 0, viewportAnchor = -1;
        var pager = {
            p: initial, n: total, first: -1,
            switchBoundary: function(toPinned) {
                setForced(toPinned);
                this.n = totalPages();
                this.p = columnAt(toPinned ? breakAt : breakAt - 1, this.n,
                    Math.max(0, Math.min(this.n - 1, this.p + (toPinned ? leaves : -leaves))));
                this.go();
            },
            next: function() {
                if (split && !forced && this.p + leaves > columnAt(breakAt - 1, this.n, this.n - 1)) {
                    this.switchBoundary(true);
                } else if (this.p < this.n - 1) {
                    this.p = Math.min(this.n - 1, this.p + leaves); this.go();
                } else JpnEpubBridge.nextChapter();
            },
            prev: function() {
                var pinned = split && forced ? columnAt(breakAt, this.n, -1) : -1;
                if (pinned >= 0 && this.p >= pinned && this.p - leaves < pinned && this.p > 0) {
                    this.switchBoundary(false);
                } else if (this.p > 0) {
                    this.p = Math.max(0, this.p - leaves); this.go();
                } else JpnEpubBridge.prevChapter();
            },
            reflowFontAt: function(offset) {
                if (split && breakAt !== offset) return false;
                if (!pinText(offset)) return false;
                var self = this;
                cancelAnimationFrame(fontFrame);
                fontFrame = requestAnimationFrame(function() {
                    // Android WebView applies its text zoom before this frame.
                    configure();
                    self.n = totalPages();
                    self.p = columnAt(offset, self.n, 0);
                    self.go();
                });
                return true;
            },
            readFirst: function() {
                // Text spilling over from the previous leaf (e.g. unwrapped
                // code) does not belong to a leaf with an explicit boundary.
                var minimum = forced && this.p === columnAt(breakAt, this.n, -1) ? breakAt : 0;
                return anchors.firstOnPage(clientW, leadingLeaf + textInset, minimum);
            },
            go: function(keepViewportAnchor) {
                scroller.scrollLeft = this.p * pitch;
                this.first = this.readFirst();
                if (!keepViewportAnchor) viewportAnchor = this.first;
                report(this.p, this.n, this.first, leaves);
            }
        };
        window.JpnEpubPager = pager;
        pager.go();
        var scheduled = false;
        pager.onViewportChange = function() {
            if (scheduled) return;
            scheduled = true;
            requestAnimationFrame(function() {
                scheduled = false;
                var previousTotal = pager.n;
                if (!configure()) return;
                pager.n = totalPages();
                var offset = viewportAnchor;
                pager.p = columnAt(offset, pager.n, Math.round((pager.n - 1) * pager.p /
                    Math.max(1, previousTotal - 1)));
                scroller.scrollLeft = pager.p * pitch;
                // A containing column isn't sufficient: after rotation the
                // old first character may be halfway down that column.
                if (offset >= 0 && pager.readFirst() !== offset && pinText(offset)) {
                    pager.n = totalPages();
                    pager.p = columnAt(offset, pager.n, pager.p);
                }
                // Configuration and insets may arrive in different frames.
                // Never replace the pre-rotation anchor with an intermediate one.
                pager.go(true);
            });
        };
        window.addEventListener('resize', pager.onViewportChange);
    }

    function settledLayout() { requestAnimationFrame(function() { requestAnimationFrame(afterLayout); }); }
    if (document.fonts) document.fonts.ready.then(settledLayout, settledLayout);
    else settledLayout();
}
