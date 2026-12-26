// Runs app/src/main/assets/generic_injects.js against a small DOM with a MutationObserver, and checks how it
// treats embedded video iframes. Usage: node generic_injects_iframe_fullscreen_test.js <path to generic_injects.js>
"use strict";
const fs = require("fs");
const vm = require("vm");

const source = fs.readFileSync(process.argv[2], "utf8");
let failures = 0;
let checks = 0;

function check(name, condition, detail) {
    checks++;
    if (!condition) {
        failures++;
        console.log("FAIL " + name + (detail ? ": " + detail : ""));
    }
}

class El {
    constructor(doc, tag) {
        this.ownerDocument = doc;
        this.nodeType = 1;
        this.tagName = tag.toUpperCase();
        this.attrs = new Map();
        this.childNodes = [];
        this.parentNode = null;
        this.writes = 0;
    }
    getAttribute(n) { return this.attrs.has(n) ? this.attrs.get(n) : null; }
    hasAttribute(n) { return this.attrs.has(n); }
    setAttribute(n, v) {
        const old = this.getAttribute(n);
        this.attrs.set(n, String(v));
        this.writes++;
        if (old !== String(v)) this.ownerDocument.queue({ type: "attributes", target: this, attributeName: n, addedNodes: [] });
    }
    appendChild(c) {
        c.parentNode = this;
        this.childNodes.push(c);
        this.ownerDocument.queue({ type: "childList", target: this, addedNodes: [c] });
        return c;
    }
    descendants() {
        const out = [];
        const walk = (n) => { for (const c of n.childNodes) { out.push(c); walk(c); } };
        walk(this);
        return out;
    }
    querySelectorAll(sel) {
        if (sel !== "iframe") throw new Error("unsupported selector " + sel);
        return this.descendants().filter((n) => n.tagName === "IFRAME");
    }
}

class Doc extends El {
    constructor() {
        super(null, "#document");
        this.ownerDocument = this;
        this.nodeType = 9;
        this.baseURI = "https://site.example/page";
        this.documentElement = null;
        this.records = [];
        this.observers = [];
        this.observing = false;
        this.deliveries = 0;
        this.listeners = {};
    }
    addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
    queue(record) {
        // like the DOM, mutations before any observer is registered are not recorded
        if (!this.observing) return;
        this.records.push(record);
        if (this.records.length === 1) Promise.resolve().then(() => this.flush());
    }
    flush() {
        // deliver in batches, and stop a runaway observer loop
        while (this.records.length) {
            if (++this.deliveries > 1000) throw new Error("observer loop: more than 1000 deliveries");
            const batch = this.records;
            this.records = [];
            for (const obs of this.observers) {
                const mine = batch.filter((r) => obs.accepts(r));
                if (mine.length) obs.callback(mine, obs);
            }
        }
    }
}

function makeMutationObserver(doc) {
    return class MutationObserver {
        constructor(cb) { this.callback = cb; this.options = null; }
        observe(target, options) { this.target = target; this.options = options || {}; doc.observers.push(this); doc.observing = true; }
        disconnect() { doc.observers = doc.observers.filter((o) => o !== this); }
        accepts(r) {
            const o = this.options;
            if (r.type === "childList" && !o.childList) return false;
            if (r.type === "attributes") {
                if (!o.attributes) return false;
                if (o.attributeFilter && !o.attributeFilter.includes(r.attributeName)) return false;
            }
            if (r.target === this.target) return true;
            if (!o.subtree) return false;
            for (let n = r.target.parentNode; n; n = n.parentNode) if (n === this.target) return true;
            // a document observes its whole tree
            return this.target.nodeType === 9;
        }
    };
}

function newPage(options) {
    options = options || {};
    const doc = new Doc();
    const html = new El(doc, "html");
    const body = new El(doc, "body");
    if (!options.noDocumentElement) {
        doc.documentElement = html;
        doc.childNodes.push(html);
        html.parentNode = doc;
        html.appendChild(body);
    }
    doc.records = [];
    const win = {
        addEventListener() {},
        MutationObserver: makeMutationObserver(doc),
    };
    win.window = win;
    win.document = doc;
    const context = vm.createContext(Object.assign(win, { URL, Promise, setTimeout, console }));
    return { doc, html, body, win, context };
}

function run(page) { vm.runInContext(source, page.context); }

async function settle(page) { for (let i = 0; i < 5; i++) await new Promise((r) => setImmediate(r)); page.doc.flush(); }

function iframe(page, attrs, parent) {
    const f = new El(page.doc, "iframe");
    for (const [k, v] of Object.entries(attrs || {})) f.attrs.set(k, v);
    (parent || page.body).appendChild(f);
    return f;
}

function allowed(f) {
    return (f.getAttribute("allow") || "").split(";").map((s) => s.trim().split(/\s+/)[0].toLowerCase()).filter(Boolean);
}

function isPatched(f) {
    const a = allowed(f);
    return f.hasAttribute("allowfullscreen") && a.includes("fullscreen") && a.includes("autoplay");
}

(async () => {
    // existing iframes at injection time
    {
        const p = newPage();
        const yt = iframe(p, { src: "https://www.youtube.com/embed/abc" });
        const vimeo = iframe(p, { src: "https://player.vimeo.com/video/1", allow: "autoplay; encrypted-media; picture-in-picture" });
        const dm = iframe(p, { src: "//www.dailymotion.com/embed/video/x1" });
        const twitch = iframe(p, { src: "https://player.twitch.tv/?channel=x&parent=site.example" });
        const other = iframe(p, { src: "/player/embed.html" });
        const lazy = iframe(p, { "data-src": "https://www.youtube-nocookie.com/embed/zzz" });
        const lazyBlank = iframe(p, { src: "about:blank", "data-src": "https://player.vimeo.com/video/3" });
        const lazyData = iframe(p, { src: "data:text/html,", "data-src": "https://www.twitch.tv/embed" });
        const already = iframe(p, { src: "https://youtu.be/abc", allowfullscreen: "", allow: "fullscreen *; autoplay 'src'" });
        const ad = iframe(p, { src: "https://ads.example.net/frame.html" });
        const blank = iframe(p, { src: "about:blank" });
        const empty = iframe(p, {});
        const lookalike = iframe(p, { src: "https://notyoutube.com/embed-not/x" });
        const alreadyWrites = already.writes;
        run(p);
        await settle(p);
        for (const [name, f] of Object.entries({ yt, vimeo, dm, twitch, other, lazy, lazyBlank, lazyData })) {
            check("existing " + name + " patched", isPatched(f), f.getAttribute("allow"));
        }
        check("existing directives kept", vimeo.getAttribute("allow") === "autoplay; encrypted-media; picture-in-picture; fullscreen", vimeo.getAttribute("allow"));
        check("already allowed iframe untouched", already.writes === alreadyWrites && already.getAttribute("allow") === "fullscreen *; autoplay 'src'", already.getAttribute("allow"));
        check("allowfullscreen kept once", yt.getAttribute("allowfullscreen") === "");
        check("ad iframe untouched", !ad.hasAttribute("allowfullscreen") && ad.getAttribute("allow") === null);
        check("about:blank iframe untouched", !blank.hasAttribute("allowfullscreen"));
        check("iframe without src untouched", !empty.hasAttribute("allowfullscreen"));
        check("lookalike host with non player path untouched", !lookalike.hasAttribute("allowfullscreen"), lookalike.getAttribute("src"));
    }

    // dynamically inserted iframes, nested ones included
    {
        const p = newPage();
        run(p);
        const late = iframe(p, { src: "https://www.youtube.com/embed/late" });
        const wrapper = new El(p.doc, "div");
        const nested = new El(p.doc, "iframe");
        nested.attrs.set("src", "https://player.vimeo.com/video/2");
        wrapper.appendChild(nested);
        p.body.appendChild(wrapper);
        const ad = iframe(p, { src: "https://ads.example.net/x" });
        await settle(p);
        check("inserted iframe patched", isPatched(late), late.getAttribute("allow"));
        check("inserted nested iframe patched", isPatched(nested), nested.getAttribute("allow"));
        check("inserted ad iframe untouched", !ad.hasAttribute("allowfullscreen"));
    }

    // iframe inserted empty, then given a video src
    {
        const p = newPage();
        run(p);
        const f = iframe(p, {});
        await settle(p);
        check("empty inserted iframe untouched", !f.hasAttribute("allowfullscreen"));
        f.setAttribute("src", "https://www.dailymotion.com/embed/video/x2");
        await settle(p);
        check("iframe patched after src is set", isPatched(f), f.getAttribute("allow"));
        const writes = f.writes;
        f.setAttribute("data-src", "https://www.dailymotion.com/embed/video/x2");
        await settle(p);
        check("second pass writes nothing", f.writes === writes + 1, "writes " + (f.writes - writes));
    }

    // document start: no document element yet
    {
        const p = newPage({ noDocumentElement: true });
        run(p);
        const html = new El(p.doc, "html");
        const body = new El(p.doc, "body");
        html.appendChild(body);
        p.doc.documentElement = html;
        p.doc.appendChild(html);
        const f = iframe(p, { src: "https://www.youtube.com/embed/start" }, body);
        await settle(p);
        check("document start injection patches later iframe", isPatched(f), f.getAttribute("allow"));
    }

    // injected twice in the same document: one observer, no repeated writes
    {
        const p = newPage();
        run(p);
        run(p);
        check("second run adds no observer", p.doc.observers.length === 1, "observers " + p.doc.observers.length);
        const f = iframe(p, { src: "https://www.youtube.com/embed/twice", allow: "encrypted-media" });
        await settle(p);
        check("twice injected iframe patched once", f.getAttribute("allow") === "encrypted-media; fullscreen; autoplay", f.getAttribute("allow"));
    }

    // no observer loop when the page keeps changing attributes of a patched iframe
    {
        const p = newPage();
        const f = iframe(p, { src: "https://www.youtube.com/embed/loop" });
        run(p);
        await settle(p);
        const before = p.doc.deliveries;
        for (let i = 0; i < 3; i++) f.setAttribute("allow", f.getAttribute("allow"));
        await settle(p);
        check("observer settles", p.doc.deliveries - before <= 3, "deliveries " + (p.doc.deliveries - before));
    }

    console.log((failures ? "FAILED" : "OK") + " " + (checks - failures) + "/" + checks + " checks");
    process.exit(failures ? 1 : 0);
})().catch((e) => { console.log("ERROR " + (e && e.stack || e)); process.exit(1); });
