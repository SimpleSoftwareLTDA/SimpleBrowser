// Blob downloads: WebView cannot hand a blob: URL to the download listener, so a click on a blob link reads the blob and passes its data to the app.
if (!window.tvBroClicksListener && typeof location !== "undefined" && /^https?:$/.test(location.protocol)) {
    window.tvBroClicksListener = function(e) {
        if (e.target && e.target.tagName && e.target.tagName.toUpperCase() == "A" &&
            e.target.attributes && e.target.attributes.href &&
            e.target.attributes.href.value.toLowerCase().startsWith("blob:")) {
            var fileName = e.target.download;
            var url = e.target.attributes.href.value;
            var xhr=new XMLHttpRequest();
            xhr.open('GET', e.target.attributes.href.value, true);
            xhr.responseType = 'blob';
            xhr.onload = function(e) {
                if (this.status == 200) {
                    var blob = this.response;
                    var reader = new FileReader();
                    reader.readAsDataURL(blob);
                    reader.onloadend = function() {
                        const base64data = reader.result;
                        SimpleBrowser.takeBlobDownloadData(base64data, fileName, url, blob.type);
                    }
                }
            };
            xhr.send();
            e.stopPropagation();
            e.preventDefault();
        }
    };
    document.addEventListener("click", window.tvBroClicksListener);
}

// Context menu: remember the element under a touch or the virtual cursor, so a long press can open a menu for it.
if (window.tvBroTvUi !== false && !window.tvBroPointerListener) {
    window.tvBroPointerListener = true;
    window.addEventListener("touchstart", function(e) {
        window.TVBRO_activeElement = e.target;
    }, {passive: true});
    // the virtual cursor is a mouse for pages in the desktop view: its long press touches nothing
    window.addEventListener("mousemove", function(e) {
        window.TVBRO_activeElement = e.target;
    }, {capture: true, passive: true});
}

// Virtual keyboard and IME support for TV remote navigation
if (window.tvBroTvUi !== false && !window.tvBroImeListener) {
    window.tvBroImeListener = true;
    var softInputRequested = false;
    var lastFocusedEditable = null;
    var lastFocusInTime = 0;

    function isEditableElement(el) {
        if (!el) return false;
        var tag = el.tagName ? el.tagName.toUpperCase() : "";
        if (tag === "INPUT") {
            var type = (el.type || "").toLowerCase();
            return type !== "button" && type !== "submit" && type !== "reset" &&
                   type !== "checkbox" && type !== "radio" && type !== "image" &&
                   type !== "file" && type !== "range" && type !== "color" && type !== "hidden";
        }
        if (tag === "TEXTAREA") return true;
        if (el.isContentEditable) return true;
        if (el.getAttribute && el.getAttribute("contenteditable") === "true") return true;
        return false;
    }

    function requestSoftInput(el) {
        if (window.SimpleBrowser && window.SimpleBrowser.requestSoftInput) {
            softInputRequested = true;
            lastFocusedEditable = el;
            window.SimpleBrowser.requestSoftInput();
        }
    }

    document.addEventListener("focusin", function(e) {
        if (isEditableElement(e.target)) {
            lastFocusInTime = Date.now();
            requestSoftInput(e.target);
        }
    }, true);

    document.addEventListener("click", function(e) {
        if (!isEditableElement(e.target)) return;
        // Skip the synthetic click that immediately follows focusin on the same editable element
        if (e.target === lastFocusedEditable && softInputRequested && (Date.now() - lastFocusInTime) < 500) {
            return;
        }
        requestSoftInput(e.target);
    }, true);

    document.addEventListener("focusout", function(e) {
        if (!softInputRequested || !isEditableElement(e.target)) return;
        if (e.relatedTarget && isEditableElement(e.relatedTarget)) return;
        setTimeout(function() {
            if (!isEditableElement(document.activeElement)) {
                softInputRequested = false;
                lastFocusedEditable = null;
                if (window.SimpleBrowser && window.SimpleBrowser.onInputBlurred) {
                    window.SimpleBrowser.onInputBlurred();
                }
            }
        }, 100);
    }, true);
}

// Embedded video iframes: let the player go fullscreen. A player inside an iframe can only enter fullscreen
// when the iframe allows it, with the allowfullscreen attribute or with fullscreen in its allow list.
(function() {
    if (window.simpleBrowserVideoIframeFullscreen) return;
    window.simpleBrowserVideoIframeFullscreen = true;

    var VIDEO_HOSTS = [
        "youtube.com", "youtube-nocookie.com", "youtu.be", "vimeo.com", "dailymotion.com", "dai.ly",
        "twitch.tv", "vk.com", "vkvideo.ru", "rutube.ru", "ok.ru", "coub.com", "kinescope.io",
        "streamable.com", "wistia.com", "wistia.net", "loom.com", "bilibili.com"
    ];
    var PLAYER_PATH = /(^|\/)(embed|embeds|player|video|videos)(\/|$)/i;

    function hostIsVideoSite(host) {
        host = host.toLowerCase();
        for (var i = 0; i < VIDEO_HOSTS.length; i++) {
            var known = VIDEO_HOSTS[i];
            if (host === known || host.slice(-(known.length + 1)) === "." + known) return true;
        }
        return false;
    }

    function isVideoIframe(frame) {
        var src = frame.getAttribute("src") || "";
        // a lazy loaded iframe keeps a placeholder in src and the real address in data-src
        if (!src || src === "about:blank" || src.slice(0, 5).toLowerCase() === "data:") {
            src = frame.getAttribute("data-src") || "";
        }
        if (!src || src === "about:blank") return false;
        var url;
        try {
            url = new URL(src, document.baseURI);
        } catch (e) {
            return false;
        }
        return hostIsVideoSite(url.hostname) || PLAYER_PATH.test(url.pathname);
    }

    function featureName(directive) {
        return directive.replace(/^\s+|\s+$/g, "").split(/\s+/)[0].toLowerCase();
    }

    function allowVideoFullscreen(frame) {
        if (!isVideoIframe(frame)) return;
        if (!frame.hasAttribute("allowfullscreen")) frame.setAttribute("allowfullscreen", "");
        var allow = frame.getAttribute("allow") || "";
        var directives = [];
        var names = {};
        var parts = allow.split(";");
        for (var i = 0; i < parts.length; i++) {
            var directive = parts[i].replace(/^\s+|\s+$/g, "");
            if (!directive) continue;
            directives.push(directive);
            names[featureName(directive)] = true;
        }
        var missing = [];
        if (!names["fullscreen"]) missing.push("fullscreen");
        if (!names["autoplay"]) missing.push("autoplay");
        // rewrite only when something is missing, so a patched iframe is left as it is
        if (missing.length) frame.setAttribute("allow", directives.concat(missing).join("; "));
    }

    function applyTo(node) {
        // the document itself (nodeType 9) is scanned for the iframes already in the page
        if (!node || (node.nodeType !== 1 && node.nodeType !== 9)) return;
        if (node.tagName === "IFRAME") allowVideoFullscreen(node);
        // leaf elements cannot contain nested iframes; avoid querySelectorAll on every DOM insert
        if (node.nodeType === 1 && node.childElementCount === 0) return;
        if (!node.querySelectorAll) return;
        var frames = node.querySelectorAll("iframe");
        for (var i = 0; i < frames.length; i++) allowVideoFullscreen(frames[i]);
    }

    if (document.documentElement) applyTo(document);

    if (!window.simpleBrowserVideoIframeObserver && typeof MutationObserver !== "undefined") {
        // only src and data-src changes are watched besides inserted nodes: the attributes written above
        // never trigger this observer again
        window.simpleBrowserVideoIframeObserver = new MutationObserver(function(records) {
            for (var i = 0; i < records.length; i++) {
                var record = records[i];
                if (record.type === "attributes") {
                    if (record.target.tagName === "IFRAME") allowVideoFullscreen(record.target);
                    continue;
                }
                var added = record.addedNodes;
                for (var j = 0; j < added.length; j++) {
                    var node = added[j];
                    if (node.nodeType !== 1) continue;
                    if (node.tagName === "IFRAME") {
                        allowVideoFullscreen(node);
                    } else if (node.childElementCount !== 0) {
                        applyTo(node);
                    }
                }
            }
        });
        window.simpleBrowserVideoIframeObserver.observe(document, {
            childList: true, subtree: true, attributes: true, attributeFilter: ["src", "data-src"]
        });
    }
})();
