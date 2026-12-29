// Element hiding of the ad blocker in every frame. The engine gives an api:
//   styles(callback): callback({ css, generic }) with the CSS of the page (its site's selectors and the generic
//     ones every page gets) and whether to ask for the generic selectors of its classes and ids;
//   generic(classes, ids, callback): callback(css) for these classes and ids;
//   frames: true when the engine runs no script in frames of about:blank and about:srcdoc (WebView), so the
//     page hides their elements itself (their documents are of its origin, ads like to use them).
// The CSS goes into one <style> element at once; the classes and ids of the elements that appear are collected
// by a MutationObserver and asked for in batches (each name once), up to a limit, for heavy pages on weak TVs.
function tvBroHideElements(api, doc, initialResult) {
    doc = doc || document;
    if (doc.tvBroHidingStarted) return;
    doc.tvBroHidingStarted = true;

    const MAX_NAMES = 20000;
    const BATCH_DELAY_MS = 50;
    let style = null;
    let sheet = null;
    let cssText = '';
    let useAdopted = typeof CSSStyleSheet !== 'undefined' &&
        Array.isArray(doc.adoptedStyleSheets) &&
        typeof CSSStyleSheet.prototype.replaceSync === 'function';
    const rootAtStart = doc.documentElement || null;

    // the head may not exist yet at the start of the document, and pages may remove the element
    function attach() {
        if (sheet) {
            try {
                if (doc.adoptedStyleSheets.indexOf(sheet) < 0) {
                    doc.adoptedStyleSheets = doc.adoptedStyleSheets.concat(sheet);
                }
                return;
            } catch (e) {
                useAdopted = false;
                sheet = null;
            }
        }
        if (!style && cssText) {
            style = doc.createElement('style');
            style.setAttribute('data-tvbro-hiding', '');
            style.appendChild(doc.createTextNode(cssText));
        }
        if (!style) return;
        const parent = doc.head || doc.documentElement;
        if (parent && style.parentNode !== parent) parent.appendChild(style);
        if (doc.tvBroHidingState && !doc.tvBroHidingState.root && doc.documentElement) {
            doc.tvBroHidingState.root = doc.documentElement;
        }
    }

    function add(css) {
        if (!css) return;
        cssText += css;
        if (useAdopted) {
            try {
                if (!sheet) sheet = new CSSStyleSheet();
                sheet.replaceSync(cssText);
                attach();
                return;
            } catch (e) {
                useAdopted = false;
                sheet = null;
            }
        }
        if (!style) {
            style = doc.createElement('style');
            style.setAttribute('data-tvbro-hiding', '');
        }
        style.appendChild(doc.createTextNode(css));
        attach();
    }

    function start(result) {
        if (!result || (!result.css && !result.generic)) return;
        add(result.css);
        const generic = !!result.generic;
        if (!generic && !api.frames) return;

        // a frame of about:blank or about:srcdoc gets its document when it loads (an empty one before)
        function watchFrame(frame) {
            if (!api.frames || frame.tvBroHidingWatched) return;
            frame.tvBroHidingWatched = true;

            function readFrameDocument() {
                try {
                    return frame.contentDocument;
                } catch (e) {
                    // another origin: the engine runs the script there itself
                    return null;
                }
            }

            const onLoad = () => {
                const frameDocument = readFrameDocument();
                if (!frameDocument) {
                    frame.removeEventListener('load', onLoad);
                    return;
                }
                const frameUrl = frameDocument.URL || '';
                if (frameUrl.startsWith('about:')) {
                    // document.open()/write() can reset an about:blank document while preserving JS expandos
                    const state = frameDocument.tvBroHidingState;
                    if (frameDocument.tvBroHidingStarted && state && state.root && frameDocument.documentElement && frameDocument.documentElement !== state.root) {
                        frameDocument.tvBroHidingStarted = false;
                    }
                    tvBroHideElements(api, frameDocument, result);
                    if (frameUrl !== 'about:blank') frame.removeEventListener('load', onLoad);
                } else if (frameUrl) {
                    frame.removeEventListener('load', onLoad);
                }
            };

            const initialDoc = readFrameDocument();
            // cross-origin frames return null (or throw) from contentDocument: don't attach a permanent listener
            if (!initialDoc) return;
            const initialUrl = initialDoc.URL || '';
            if (initialUrl.startsWith('about:')) {
                tvBroHideElements(api, initialDoc, result);
                if (initialUrl !== 'about:blank') return;
            } else if (initialUrl) {
                return;
            }
            frame.addEventListener('load', onLoad);
        }

        let seenClasses = generic ? new Set() : null;
        let seenIds = generic ? new Set() : null;
        let classes = [];
        let ids = [];
        let names = 0;
        let timer = 0;
        let observingAttrs = generic;

        function note(element, attrName) {
            if (element.tagName === 'IFRAME' || element.tagName === 'FRAME') watchFrame(element);
            // past the limit only frames are still watched (WebView), names are not collected
            if (!generic || !observingAttrs || names + classes.length + ids.length >= MAX_NAMES) return;
            if (!attrName || attrName === 'id') {
                const id = element.id;
                if (id && typeof id === 'string' && !seenIds.has(id)) {
                    seenIds.add(id);
                    ids.push(id);
                    if (names + classes.length + ids.length >= MAX_NAMES) return;
                }
            }
            if (attrName && attrName !== 'class') return;
            if (element.hasAttribute && !element.hasAttribute('class')) return;
            const list = element.classList;
            if (!list) return;
            for (let i = 0; i < list.length; i++) {
                const name = list[i];
                if (!seenClasses.has(name)) {
                    seenClasses.add(name);
                    classes.push(name);
                    if (names + classes.length + ids.length >= MAX_NAMES) break;
                }
            }
        }

        function noteTree(root) {
            note(root, null);
            if (!root.firstElementChild || !root.querySelectorAll) return;
            const selector = !observingAttrs
                ? 'iframe,frame'
                : (api.frames ? '[id],[class],iframe,frame' : '[id],[class]');
            const elements = root.querySelectorAll(selector);
            for (let i = 0; i < elements.length; i++) note(elements[i], null);
        }

        function flush() {
            timer = 0;
            if (classes.length === 0 && ids.length === 0) return;
            const batchClasses = classes;
            const batchIds = ids;
            classes = [];
            ids = [];
            names += batchClasses.length + batchIds.length;
            api.generic(batchClasses, batchIds, add);
            if (names >= MAX_NAMES && observingAttrs) {
                observingAttrs = false;
                if (seenClasses) {
                    seenClasses.clear();
                    seenClasses = null;
                }
                if (seenIds) {
                    seenIds.clear();
                    seenIds = null;
                }
                observer.disconnect();
                // Keep watching only added frames on WebView so about:blank/about:srcdoc ads stay hidden
                if (api.frames) observer.observe(doc, { childList: true, subtree: true });
            }
        }

        function later() {
            if (!timer && generic && observingAttrs && (classes.length > 0 || ids.length > 0)) {
                timer = setTimeout(flush, BATCH_DELAY_MS);
            }
        }

        const observer = new MutationObserver(mutations => {
            for (let i = 0; i < mutations.length; i++) {
                const mutation = mutations[i];
                if (mutation.type === 'attributes') {
                    note(mutation.target, mutation.attributeName);
                } else {
                    const added = mutation.addedNodes;
                    for (let k = 0; k < added.length; k++) if (added[k].nodeType === 1) noteTree(added[k]);
                }
            }
            if (style && !style.parentNode) attach();
            later();
        });
        doc.tvBroHidingState = { root: doc.documentElement || rootAtStart };
        const observeOptions = observingAttrs
            ? { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'id'] }
            : { childList: true, subtree: true };
        observer.observe(doc, observeOptions);
        if (doc.documentElement) {
            noteTree(doc.documentElement);
            later();
        }
    }

    if (initialResult !== undefined) {
        start(initialResult);
    } else {
        api.styles(start);
    }
}
