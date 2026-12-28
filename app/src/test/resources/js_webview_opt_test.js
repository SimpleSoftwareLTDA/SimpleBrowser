// Verifies zero-waste invariants in element_hiding.js, generic_injects.js, media_controls.js,
// page_videos.js, and webview_media.js using lightweight Node.js DOM stubs.
// Usage: node js_webview_opt_test.js <path to app/src/main/assets>
"use strict";

const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const assetsDir = process.argv[2];
assert(assetsDir, "missing assets dir");
const readAsset = (name) => fs.readFileSync(path.join(assetsDir, name), "utf8");

function runElementHidingTests() {
    const src = readAsset("element_hiding.js");

    function createEnv(options = {}) {
        const createdStyles = [];
        const observers = [];
        let styleCalls = 0;
        let genericCalls = 0;

        class MockObserver {
            constructor(cb) {
                this.cb = cb;
                this.options = null;
                this.disconnected = false;
                observers.push(this);
            }
            observe(target, opts) {
                this.target = target;
                this.options = opts;
                this.disconnected = false;
            }
            disconnect() {
                this.disconnected = true;
            }
        }

        const head = { children: [], appendChild(c) { c.parentNode = this; this.children.push(c); } };
        const doc = {
            URL: options.url || "https://example.com/",
            head,
            documentElement: options.documentElement || null,
            createElement(tag) {
                const el = {
                    tagName: tag.toUpperCase(),
                    attrs: {},
                    children: [],
                    parentNode: null,
                    setAttribute(k, v) { this.attrs[k] = v; },
                    appendChild(c) { this.children.push(c); },
                };
                if (tag === "style") createdStyles.push(el);
                return el;
            },
            createTextNode(text) { return { text }; },
        };

        const api = {
            frames: options.frames !== false,
            styles(cb) {
                styleCalls++;
                cb(options.stylesResult);
            },
            generic(classes, ids, cb) {
                genericCalls++;
                if (options.onGeneric) options.onGeneric(classes, ids, cb);
            },
        };

        const timers = [];
        const context = vm.createContext({
            document: doc,
            Set,
            MutationObserver: MockObserver,
            setTimeout(fn) { timers.push(fn); return timers.length; },
            clearTimeout() {},
        });
        vm.runInContext(src, context);
        return {
            doc,
            head,
            api,
            context,
            createdStyles,
            observers,
            timers,
            getStyleCalls: () => styleCalls,
            getGenericCalls: () => genericCalls,
            run: (d) => context.tvBroHideElements(api, d),
        };
    }

    // 1. Empty css + generic:false exits early without creating <style> or MutationObserver
    {
        const env = createEnv({ stylesResult: { css: "", generic: false } });
        env.run(env.doc);
        assert.strictEqual(env.createdStyles.length, 0, "no empty <style> appended");
        assert.strictEqual(env.observers.length, 0, "no observer when nothing to hide");
    }

    // 2. Non-empty css + generic:false observes childList only and queries only iframe,frame
    {
        const queries = [];
        const root = {
            tagName: "HTML",
            firstElementChild: {},
            querySelectorAll(sel) { queries.push(sel); return []; },
        };
        const env = createEnv({ stylesResult: { css: ".ad{display:none}", generic: false }, documentElement: root });
        env.run(env.doc);
        assert.strictEqual(env.createdStyles.length, 1);
        assert.strictEqual(env.observers.length, 1);
        assert.strictEqual(JSON.stringify(env.observers[0].options), JSON.stringify({ childList: true, subtree: true }));
        assert.strictEqual(JSON.stringify(queries), JSON.stringify(["iframe,frame"]));
    }

    // 3. about:blank child frame reuses parent styles result (no second api.styles call)
    //    and cross-origin iframe does not keep a permanent load listener
    {
        const aboutDoc = {
            URL: "about:blank",
            head: { appendChild(c) { c.parentNode = this; } },
            documentElement: null,
            createElement() { return { setAttribute() {}, appendChild() {}, parentNode: null }; },
            createTextNode(t) { return { text: t }; },
        };
        const listeners = {};
        const aboutFrame = {
            tagName: "IFRAME",
            contentDocument: aboutDoc,
            addEventListener(t, fn) { listeners[t] = fn; },
            removeEventListener(t, fn) { if (listeners[t] === fn) delete listeners[t]; },
        };
        const crossListeners = {};
        const crossFrame = {
            tagName: "IFRAME",
            get contentDocument() { return null; },
            addEventListener(t, fn) { crossListeners[t] = fn; },
            removeEventListener(t, fn) { if (crossListeners[t] === fn) delete crossListeners[t]; },
        };
        const lateCrossListeners = {};
        let lateCrossDoc = { URL: "about:blank", tvBroHidingStarted: true };
        const lateCrossFrame = {
            tagName: "IFRAME",
            get contentDocument() { return lateCrossDoc; },
            addEventListener(t, fn) { lateCrossListeners[t] = fn; },
            removeEventListener(t, fn) { if (lateCrossListeners[t] === fn) delete lateCrossListeners[t]; },
        };
        const root = {
            tagName: "HTML",
            firstElementChild: {},
            querySelectorAll() { return [aboutFrame, crossFrame, lateCrossFrame]; },
        };
        const env = createEnv({ stylesResult: { css: ".ad{display:none}", generic: false }, documentElement: root });
        env.run(env.doc);
        assert.strictEqual(env.getStyleCalls(), 1, "about:blank frame must reuse parent styles");
        assert.strictEqual(aboutDoc.tvBroHidingStarted, true);
        assert.strictEqual(crossListeners.load, undefined, "already cross-origin iframe must not attach load listener");
        assert.strictEqual(typeof lateCrossListeners.load, "function");
        lateCrossDoc = null;
        lateCrossListeners.load();
        assert.strictEqual(lateCrossListeners.load, undefined, "load listener removed once iframe becomes cross-origin");
    }

    // 4. MAX_NAMES cap limits single batch growth and clears seen sets on flush
    {
        const clsList = [];
        for (let i = 0; i < 20500; i++) clsList.push("c" + i);
        const bigEl = {
            tagName: "DIV",
            id: "root",
            hasAttribute: () => true,
            classList: clsList,
        };
        const root = {
            tagName: "HTML",
            firstElementChild: {},
            querySelectorAll() { return [bigEl]; },
        };
        let sentCount = 0;
        const env = createEnv({
            stylesResult: { css: "", generic: true },
            documentElement: root,
            onGeneric(classes, ids) { sentCount += classes.length + ids.length; },
        });
        env.run(env.doc);
        assert.strictEqual(env.timers.length, 1);
        env.timers.shift()();
        assert.strictEqual(sentCount, 20000, "batch growth must be capped at MAX_NAMES");
        assert.strictEqual(JSON.stringify(env.observers[0].options), JSON.stringify({ childList: true, subtree: true }));
    }
}

function runGenericInjectsTests() {
    const src = readAsset("generic_injects.js");

    function createEnv(options = {}) {
        const docListeners = new Map();
        const winListeners = new Map();
        let requested = 0;
        let blurred = 0;
        let now = 1000;
        const timers = [];

        const document = {
            nodeType: 9,
            baseURI: options.href || "https://example.com/",
            activeElement: null,
            documentElement: options.documentElement || null,
            addEventListener(type, fn) {
                if (!docListeners.has(type)) docListeners.set(type, []);
                docListeners.get(type).push(fn);
            },
            querySelectorAll() {
                options.onQuery && options.onQuery();
                return [];
            },
        };
        const win = {
            tvBroTvUi: options.tvUi,
            addEventListener(type, fn) {
                if (!winListeners.has(type)) winListeners.set(type, []);
                winListeners.get(type).push(fn);
            },
            SimpleBrowser: {
                requestSoftInput() { requested++; },
                onInputBlurred() { blurred++; },
            },
            MutationObserver: class {
                constructor() {}
                observe() {}
            },
        };
        win.window = win;
        win.document = document;
        const context = vm.createContext(Object.assign(win, {
            location: { protocol: options.protocol || "https:" },
            URL,
            Date: { now: () => now },
            setTimeout(fn) { timers.push(fn); return timers.length; },
        }));
        vm.runInContext(src, context);
        return {
            win,
            document,
            docListeners,
            winListeners,
            timers,
            runAgain: () => vm.runInContext(src, context),
            advanceMs: (ms) => { now += ms; },
            dispatchDoc(type, target, extra = {}) {
                for (const fn of docListeners.get(type) || []) fn(Object.assign({ target }, extra));
            },
            dispatchWin(type, event) {
                for (const fn of winListeners.get(type) || []) fn(event);
            },
            getRequested: () => requested,
            getBlurred: () => blurred,
        };
    }

    // 1. Non-http(s) documents skip blob click listener
    {
        const env = createEnv({ protocol: "about:" });
        assert.strictEqual(env.win.tvBroClicksListener, undefined);
    }

    // 2. Pointer listener has re-entry guard and removes TVBRO_touchStartX/Y
    {
        const env = createEnv({ tvUi: true });
        assert.strictEqual((env.winListeners.get("touchstart") || []).length, 1);
        assert.strictEqual((env.winListeners.get("mousemove") || []).length, 1);
        env.runAgain();
        assert.strictEqual((env.winListeners.get("touchstart") || []).length, 1);
        assert.strictEqual((env.winListeners.get("mousemove") || []).length, 1);
        const target = { tagName: "DIV" };
        env.dispatchWin("touchstart", { target, touches: [{ clientX: 1, clientY: 2 }] });
        assert.strictEqual(env.win.TVBRO_activeElement, target);
        assert.strictEqual("TVBRO_touchStartX" in env.win, false);
        assert.strictEqual("TVBRO_touchStartY" in env.win, false);
    }

    // 3. Phone UI (tvBroTvUi === false) skips pointer and IME listeners
    {
        const env = createEnv({ tvUi: false });
        assert.strictEqual((env.winListeners.get("touchstart") || []).length, 0);
        assert.strictEqual((env.winListeners.get("mousemove") || []).length, 0);
        assert.strictEqual(env.win.tvBroImeListener, undefined);
    }

    // 4. IME listener deduplicates focusin+click, re-requests after 500ms, ignores non-editable blur
    {
        const env = createEnv({ tvUi: true });
        const input = { tagName: "INPUT", type: "text" };
        const div = { tagName: "DIV" };

        env.document.activeElement = div;
        env.dispatchDoc("focusout", div);
        assert.strictEqual(env.timers.length, 0, "non-editable focusout must not schedule timer");

        env.document.activeElement = input;
        env.dispatchDoc("focusin", input);
        env.advanceMs(50);
        env.dispatchDoc("click", input);
        assert.strictEqual(env.getRequested(), 1, "immediate click after focusin must not double-fire");

        env.advanceMs(600);
        env.dispatchDoc("click", input);
        assert.strictEqual(env.getRequested(), 2, "later click on focused input re-requests IME");

        env.document.activeElement = div;
        env.dispatchDoc("focusout", input, { relatedTarget: div });
        assert.strictEqual(env.timers.length, 1);
        env.timers.shift()();
        assert.strictEqual(env.getBlurred(), 1);

        // Once blurred, another focusout does not fire onInputBlurred again
        env.dispatchDoc("focusout", input, { relatedTarget: div });
        assert.strictEqual(env.timers.length, 0);
    }

    // 5. Skips applyTo(document) before documentElement exists and stores observer ref
    {
        let queried = 0;
        const env = createEnv({ onQuery: () => { queried++; } });
        assert.strictEqual(queried, 0);
        assert.ok(env.win.simpleBrowserVideoIframeObserver);
    }
}

function runMediaControlsTests() {
    const src = readAsset("media_controls.js");

    function HTMLMediaElement() {}
    const listeners = {};
    const sent = [];
    let now = 1000;
    let rectCalls = 0;
    const mediaList = [];
    const doc = {
        fullscreenElement: null,
        webkitFullscreenElement: null,
        querySelectorAll() { return mediaList; },
    };
    const win = {
        addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
    };
    const context = vm.createContext({
        window: win,
        document: doc,
        HTMLMediaElement,
        Date: { now: () => now },
        console,
    });
    vm.runInContext(src, context);
    context.tvBroWatchMedia((msg) => sent.push(JSON.parse(msg)));

    const dispatch = (type, event) => {
        for (const fn of listeners[type] || []) fn(event || {});
    };

    // 1. No {media: false} posted when lastState === ''
    dispatch("pagehide");
    dispatch("pageshow", { persisted: true });
    dispatch("fullscreenchange");
    assert.strictEqual(sent.length, 0);

    // 2. pick() calls getBoundingClientRect() once per element (and 0 times for 1 element)
    function makeVideo(area, currentTime) {
        const v = Object.create(HTMLMediaElement.prototype);
        v.paused = false;
        v.ended = false;
        v.readyState = 4;
        v.playbackRate = 1;
        v.currentTime = currentTime;
        v.duration = 120;
        v.muted = false;
        v.volume = 1;
        v.currentSrc = "https://cdn.example.com/v.mp4";
        v.isConnected = true;
        v.getBoundingClientRect = () => {
            rectCalls++;
            return { width: area, height: 1 };
        };
        return v;
    }

    const v1 = makeVideo(100, 0);
    const v2 = makeVideo(400, 0);
    const v3 = makeVideo(200, 0);
    mediaList.push(v1, v2, v3);
    dispatch("loadedmetadata", { target: v1 });
    assert.strictEqual(rectCalls, 3, "getBoundingClientRect must be called once per element");
    assert.strictEqual(sent.length, 1);

    // 3. timeupdate throttles to 5s unless rate changed or drift > 1.5s
    sent.length = 0;
    now += 2000;
    v2.currentTime = 2;
    dispatch("timeupdate", { target: v2 });
    assert.strictEqual(sent.length, 0, "normal 2s timeupdate must be throttled");

    now += 3100;
    v2.currentTime = 5.1;
    dispatch("timeupdate", { target: v2 });
    assert.strictEqual(sent.length, 1, "timeupdate after 5s posts drift correction");

    now += 1000;
    v2.currentTime = 30;
    dispatch("timeupdate", { target: v2 });
    assert.strictEqual(sent.length, 2, "large drift > 1.5s posts immediately");

    // 4. pagehide after media was reported sends {media: false} once
    dispatch("pagehide");
    assert.strictEqual(sent.length, 3);
    assert.strictEqual(JSON.stringify(sent[2]), JSON.stringify({ media: false }));
    dispatch("pagehide");
    assert.strictEqual(sent.length, 3);
}

function runPageVideosAndWrapperTests() {
    const pageVideosSrc = readAsset("page_videos.js");
    const mediaControlsSrc = readAsset("media_controls.js");
    const wrapperSrc = readAsset("webview_media.js");

    const winListeners = {};
    const docListeners = {};
    const sent = [];
    const clearedTimers = [];
    const timers = new Map();
    let nextTimer = 1;
    let docQueries = 0;

    function HTMLMediaElement() {}
    const doc = {
        title: "Demo",
        addEventListener(type, fn) { (docListeners[type] = docListeners[type] || []).push(fn); },
        querySelectorAll() { docQueries++; return []; },
    };
    const win = {
        addEventListener(type, fn) { (winListeners[type] = winListeners[type] || []).push(fn); },
    };
    const context = vm.createContext({
        window: win,
        document: doc,
        location: { href: "https://example.com/watch" },
        HTMLMediaElement,
        setTimeout(fn) { const id = nextTimer++; timers.set(id, fn); return id; },
        clearTimeout(id) { clearedTimers.push(id); timers.delete(id); },
        Date: { now: () => 1000 },
    });
    vm.runInContext(pageVideosSrc, context);
    context.tvBroWatchPageVideos((msg) => sent.push(JSON.parse(msg)));

    const dispatchWin = (type, event) => {
        for (const fn of winListeners[type] || []) fn(event || {});
    };

    // 1. No {videos: []} posted when order.length === 0
    dispatchWin("pagehide");
    dispatchWin("pageshow", { persisted: true });
    assert.strictEqual(sent.length, 0);

    // 2. loadedmetadata inspects e.target only (no document.querySelectorAll('video'))
    const videoEl = {
        tagName: "VIDEO",
        currentSrc: "https://cdn.example.com/movie.mp4",
        src: "",
        videoWidth: 1280,
        videoHeight: 720,
        duration: 60,
        firstElementChild: null,
        querySelectorAll() { throw new Error("must not query sources without child elements"); },
    };
    dispatchWin("loadedmetadata", { target: videoEl });
    assert.strictEqual(docQueries, 0);
    assert.strictEqual(timers.size, 1);

    // 3. pagehide clears pending timer and emits {videos: []} when order.length > 0
    const pendingId = Array.from(timers.keys())[0];
    dispatchWin("pagehide");
    assert.strictEqual(JSON.stringify(clearedTimers), JSON.stringify([pendingId]));
    assert.strictEqual(sent.length, 1);
    assert.strictEqual(JSON.stringify(sent[0]), JSON.stringify({ videos: [] }));

    // 4. Flushed payload omits ua field
    videoEl.duration = 90;
    dispatchWin("durationchange", { target: videoEl });
    const flushFn = Array.from(timers.values())[0];
    timers.clear();
    flushFn();
    assert.strictEqual(sent.length, 2);
    assert.strictEqual("ua" in sent[1], false, "ua must not be sent from JS");
    assert.strictEqual(sent[1].videos[0].url, "https://cdn.example.com/movie.mp4");

    // 5. webview_media.js works without page_videos.js loaded
    const wWin = {
        tvBroMedia: { postMessage() {}, onmessage: null },
        addEventListener() {},
    };
    const wCtx = vm.createContext({
        window: wWin,
        document: { fullscreenElement: null, querySelectorAll: () => [] },
        HTMLMediaElement,
        Date: { now: () => 1000 },
    });
    vm.runInContext(mediaControlsSrc, wCtx);
    vm.runInContext(wrapperSrc, wCtx);
    assert.strictEqual(typeof wWin.tvBroMediaCommand, "function");
}

runElementHidingTests();
runGenericInjectsTests();
runMediaControlsTests();
runPageVideosAndWrapperTests();
console.log("OK js_webview_opt_test");
