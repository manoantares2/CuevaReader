(function () {
    const root = document.body;
    if (!root) return null;
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    const range = document.createRange();
    const width = document.documentElement.clientWidth;
    const height = document.documentElement.clientHeight;

    function intersects(rect) {
        return rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.bottom > 0 &&
            rect.left < width && rect.top < height;
    }

    function visiblePrefix(node, end) {
        range.setStart(node, 0);
        range.setEnd(node, end);
        return Array.from(range.getClientRects()).some(intersects);
    }

    let node;
    while ((node = walker.nextNode())) {
        if (!node.nodeValue.trim() || node.parentElement.closest('script, style, noscript, template')) continue;
        if (window.getComputedStyle(node.parentElement).visibility !== 'visible') continue;
        if (!visiblePrefix(node, node.length)) continue;
        let low = 0;
        let high = node.length;
        while (low < high) {
            const middle = Math.floor((low + high) / 2);
            if (visiblePrefix(node, middle + 1)) high = middle;
            else low = middle + 1;
        }
        const block = node.parentElement.closest('p, h1, h2, h3, h4, h5, h6, li, pre, blockquote, dt, dd, figcaption, td') || node.parentElement;
        range.setStart(node, low);
        range.setEndAfter(block);
        const text = range.toString().replace(/\s+/g, ' ').trim().slice(0, 160);
        if (text) return text;
    }
    return null;
})()