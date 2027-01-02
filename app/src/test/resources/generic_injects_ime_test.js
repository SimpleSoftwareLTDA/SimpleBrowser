// Runs app/src/main/assets/generic_injects.js against a small DOM and checks how it detects editable
// elements for TV virtual keyboard input. Usage: node generic_injects_ime_test.js <path to generic_injects.js>
"use strict";

const assert = require("assert");
const fs = require("fs");
const vm = require("vm");

const scriptPath = process.argv[2];
assert(scriptPath, "missing script path");
const source = fs.readFileSync(scriptPath, "utf8");

function makeElement(tagName, opts = {}) {
    const attrs = new Map();
    if (opts.attrs) {
        for (const [k, v] of Object.entries(opts.attrs)) attrs.set(k.toLowerCase(), String(v));
    }
    const el = {
        nodeType: 1,
        tagName: tagName.toUpperCase(),
        type: opts.type || "",
        disabled: Boolean(opts.disabled),
        readOnly: Boolean(opts.readOnly),
        isContentEditable: Boolean(opts.isContentEditable),
        parentElement: opts.parentElement || null,
        shadowRoot: opts.shadowRoot || null,
        childElementCount: 0,
        getAttribute(name) {
            const key = name.toLowerCase();
            return attrs.has(key) ? attrs.get(key) : null;
        },
        hasAttribute(name) {
            return attrs.has(name.toLowerCase());
        },
        setAttribute(name, value) {
            attrs.set(name.toLowerCase(), String(value));
        },
        querySelectorAll() {
            return [];
        },
    };
    return el;
}

const listeners = new Map();
let requested = 0;
let blurred = 0;
const timers = [];

const document = {
    nodeType: 9,
    baseURI: "https://example.com/",
    activeElement: null,
    addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
    },
    querySelectorAll() {
        return [];
    },
};

const viewportListeners = [];
const visualViewport = {
    height: 540,
    offsetTop: 0,
    addEventListener(type, fn) {
        if (type === "resize") viewportListeners.push(fn);
    },
};

const windowObj = {
    innerHeight: 540,
    visualViewport,
    addEventListener() {},
    SimpleBrowser: {
        requestSoftInput() {
            requested++;
        },
        onInputBlurred() {
            blurred++;
        },
    },
};

const context = {
    window: windowObj,
    document,
    URL,
    setTimeout(fn) {
        timers.push(fn);
        return timers.length;
    },
};
vm.runInNewContext(source, context, { filename: scriptPath });

function dispatch(type, target, extra = {}) {
    const fns = listeners.get(type) || [];
    const event = Object.assign({ target }, extra);
    for (const fn of fns) fn(event);
}

function flushTimers() {
    while (timers.length) {
        timers.shift()();
    }
}

function resetCounts() {
    requested = 0;
    blurred = 0;
}

// 1. Standard inputs & non-text / disabled / readonly inputs
resetCounts();
dispatch("focusin", makeElement("input", { type: "text" }));
dispatch("focusin", makeElement("input", { type: "search" }));
dispatch("focusin", makeElement("input", { type: "password" }));
dispatch("focusin", makeElement("textarea"));
assert.strictEqual(requested, 4, "text/search/password/textarea must request soft input");

resetCounts();
for (const type of ["button", "submit", "reset", "checkbox", "radio", "image", "file", "range", "color", "hidden"]) {
    dispatch("click", makeElement("input", { type }));
}
dispatch("focusin", makeElement("input", { type: "text", disabled: true }));
dispatch("focusin", makeElement("input", { type: "text", readOnly: true }));
dispatch("focusin", makeElement("textarea", { disabled: true }));
dispatch("focusin", makeElement("textarea", { readOnly: true }));
assert.strictEqual(requested, 0, "non-text, disabled, and readonly inputs must not request soft input");

// 2. Rich editors (Instagram DMs / X): contenteditable variants
resetCounts();
const ceTrue = makeElement("div", { attrs: { contenteditable: "true" } });
const ceOther = makeElement("div", { attrs: { contenteditable: "true" } });
// isContentEditable is inherited in a real DOM: focus can land on a child of the editor
const ceChild = makeElement("p", { isContentEditable: true, parentElement: ceTrue });
dispatch("focusin", ceTrue);
dispatch("focusin", makeElement("div", { attrs: { contenteditable: "" } }));
dispatch("focusin", makeElement("div", { attrs: { contenteditable: "plaintext-only" } }));
dispatch("click", ceChild);
assert.strictEqual(requested, 4, "rich editors and their children must request soft input");

resetCounts();
dispatch("click", makeElement("span", { attrs: { contenteditable: "false" } }));
assert.strictEqual(requested, 0, "a contenteditable=false island must not request soft input");

// 3. Shadow DOM composedPath & deepActiveElement
resetCounts();
const shadowInput = makeElement("input", { type: "text" });
const shadowHost = makeElement("x-composer", { shadowRoot: { activeElement: shadowInput } });
dispatch("focusin", shadowHost, { composedPath: () => [shadowInput, shadowHost] });
assert.strictEqual(requested, 1, "Shadow DOM editable via composedPath must request soft input");

document.activeElement = shadowHost;
dispatch("focusout", shadowHost, { composedPath: () => [shadowInput, shadowHost] });
flushTimers();
assert.strictEqual(blurred, 0, "focus remaining inside shadow DOM editable must not blur");

// 4. focusout moving between editables vs leaving to non-editable
resetCounts();
dispatch("focusout", ceTrue, { relatedTarget: ceOther });
flushTimers();
assert.strictEqual(blurred, 0, "moving between editables must not blur");

const nonEditable = makeElement("div");
document.activeElement = nonEditable;
dispatch("focusout", ceTrue, { relatedTarget: nonEditable });
flushTimers();
assert.strictEqual(blurred, 1, "moving to non-editable must blur");

// 5. The keyboard covers a field that the page focused itself
function resizeViewport(height) {
    visualViewport.height = height;
    for (const fn of viewportListeners) fn();
}
function focusField(bottom, opts) {
    const field = makeElement("div", opts || { attrs: { contenteditable: "true" } });
    field.scrolls = 0;
    field.getBoundingClientRect = () => ({ bottom });
    field.scrollIntoView = () => field.scrolls++;
    document.activeElement = field;
    return field;
}
const covered = focusField(520);
resizeViewport(308);
assert.strictEqual(covered.scrolls, 1, "a field behind the keyboard must be scrolled into view");
resizeViewport(540);
assert.strictEqual(covered.scrolls, 1, "closing the keyboard must not scroll");
const inView = focusField(100);
resizeViewport(308);
assert.strictEqual(inView.scrolls, 0, "a visible field must not be scrolled");
resizeViewport(540);
const notField = focusField(520, {});
resizeViewport(308);
assert.strictEqual(notField.scrolls, 0, "only editable elements are scrolled");

console.log("OK generic_injects IME detection");
