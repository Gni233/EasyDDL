// Usage: node tools/Test-AndroidCourseEditor.cjs [--html /tmp/course-editor-fixture.html]
// No network, real account, or Android device. The optional HTML opens in any local browser.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const asset = fs.readFileSync(path.resolve(__dirname, '../core/src/main/assets/chaoxing-local-draft.js'), 'utf8');
const token = 'fixture';
const code = mobile => {
    const named = asset.replace('__EASYDDL_DRAFT_TOKEN__', token);
    return mobile ? named.replace('__EASYDDL_DRAFT_APPEARANCE__', 'android') : named;
};
const name = '一份很长的附件文件名'.repeat(12) + '-final.pdf';

if (process.argv[2] === '--html') {
    if (!process.argv[3]) throw new Error('Select an HTML output file');
    fs.writeFileSync(process.argv[3], `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>EasyDDL 本地模拟作答（非实机）</title>
<style>html{font-size:32px} main{width:min(100%,280px);margin:auto} body{margin:0} </style>
<main><h1>题目正文</h1><p>请说明你的推理。</p><form><textarea name="answer_fixture"></textarea><button type="button">提交</button></form></main>
<script>let room;const actual=Element.prototype.attachShadow;Element.prototype.attachShadow=function(opts){room=actual.call(this,opts);return room;}</script>
<script>${code(true).replaceAll('</script', '<\\/script')}</script>
<script>
 const answer=room.querySelector('textarea');answer.value='答案仍在本机草稿中。';answer.dispatchEvent(new Event('input'));
 const items=new DataTransfer();items.items.add(new File(['fixture'],${JSON.stringify(name)}));
 room.querySelector('section').dispatchEvent(new DragEvent('drop',{dataTransfer:items}));
 document.fonts.ready.then(() => {
  const section=room.querySelector('section'), buttons=[...room.querySelectorAll('button:not([hidden])')];
  const bounds=section.getBoundingClientRect();
  const complete=buttons.every(button => {
   const r=button.getBoundingClientRect();return r.height>=48 && r.left>=bounds.left-.5 && r.right<=bounds.right+.5;
  });
  const remove=room.querySelector('li button');
  remove.focus();
  remove.click();
  const focus=room.activeElement===room.querySelector('button');
  const note=room.querySelector('#review-note').textContent.includes('以平台确认的结果为准');
  const report=document.createElement('output');
  report.textContent='模拟布局：按钮未溢出/至少48px '+complete+'；移除后焦点回添加 '+focus+'；复核说明 '+note+'。';
  document.querySelector('main').append(report);
 });
</script>`, {flag: 'wx'});
    process.exit(0);
}

class Element {
    constructor() {
        this.listeners = new Map();
        this.children = [];
        this.dataset = {};
        this.value = '';
        this.textContent = '';
        this.hidden = false;
        this.style = {setProperty: (property, value) => { this.style[property] = value; }};
    }
    get textContent() { return this.text; }
    set textContent(value) { this.text = value; this.children = []; }
    addEventListener(type, callback) { this.listeners.set(type, callback); }
    run(type, args = {}) { this.listeners.get(type)({preventDefault() {}, stopPropagation() {}, ...args}); }
    append(...children) { this.children.push(...children); }
    get lastElementChild() { return this.children.at(-1); }
    setAttribute(name, val) { this[name] = val; }
    removeAttribute(name) { delete this[name]; }
    closest() { return null; }
    getAttribute(key) { return key === 'name' ? 'answer_fixture' : null; }
    getClientRects() { return [1]; }
}
function open(mobile, baseline) {
    const actions = new Element();
    actions.textContent = '提交';
    const original = new Element();
    original.isConnected = true;
    original.value = baseline;
    const selectors = new Map();
    const shadow = new Element();
    shadow.querySelector = key => {
        if (!mobile && key.endsWith('-state]')) return null;
        if (!selectors.has(key)) selectors.set(key, Object.assign(new Element(), {hidden: key === '[data-restore]'}));
        return selectors.get(key);
    };
    original.before = candidate => { original.editor = candidate; };
    const doc = new Element();
    doc.body = new Element();
    doc.createElement = () => Object.assign(new Element(), {attachShadow: () => shadow,
        focus(options) { this.focusOptions = options; shadow.activeElement = this; }});
    doc.querySelectorAll = selector => selector.startsWith('button,') ? [actions] : [original];
    const win = new Element();
    const location = {href: 'file:///fixture.html'};
    const messages = [];
    const port = {postMessage: value => messages.push(JSON.parse(value))};
    vm.runInNewContext(code(mobile), {window: win, document: doc, location, Element,
        setTimeout, MutationObserver: class { observe() {} }, fetch: async () => ({ok: false})});
    win.run('message', {data: 'EasyDDL local editor ' + token + ' ' + location.href, ports: [port]});
    assert.equal(original.style.display, 'none');
    assert.deepEqual(messages.shift(), {ready: true});
    return {shadow, port, messages};
}

(async () => {
    const {shadow, port, messages} = open(true, '');
    const state = shadow.querySelector('[data-editor-state]');
    const counter = shadow.querySelector('[data-attachment-state]');
    const input = shadow.querySelector('textarea');
    const files = shadow.querySelector('ul');
    assert.match(shadow.innerHTML, /<h2>作答草稿<\/h2>/);
    assert.match(shadow.innerHTML, /min-block-size:48px/);
    assert.match(shadow.innerHTML, /minmax\(0, 1fr\)/);
    assert.match(shadow.innerHTML, /aria-describedby="review-note"/);
    assert.match(shadow.innerHTML, /使用课程平台的提交按钮。以平台确认的结果为准/);
    assert.equal(state.textContent, '尚未填写');
    assert.equal(counter.textContent, '暂无待加入附件');
    input.value = '答案仍在本机草稿中。';
    input.run('input');
    assert.equal(state.textContent, '本机草稿 · 未确认提交');
    assert.equal(messages.at(-1).text, input.value);

    const addButton = shadow.querySelector('button');
    addButton.focus = options => { addButton.focusOptions = options; shadow.activeElement = addButton; };
    const localFile = {name, lastModified: 1, size: 7};
    const secondFile = {name: '第二份文件', lastModified: 2, size: 2};
    shadow.querySelector('section').run('drop', {dataTransfer: {files: [localFile, secondFile], types: ['Files']}});
    assert.equal(counter.textContent, '2 个待加入');
    assert.equal(files.children[0].children[0].textContent, name);
    assert.equal(files.children[0].children[1]['aria-label'], '移除 ' + name);
    files.children[0].lastElementChild.focus();
    files.children[0].lastElementChild.run('click');
    assert.equal(counter.textContent, '1 个待加入');
    assert.equal(shadow.activeElement, files.children[0].lastElementChild);
    assert.equal(shadow.activeElement.focusOptions.preventScroll, true);
    files.children[0].lastElementChild.run('click');
    assert.equal(shadow.activeElement, addButton);
    assert.equal(counter.textContent, '暂无待加入附件');

    port.onmessage({data: JSON.stringify({edits: [{slot: 'field:answer_fixture', baseline: '',
        text: '旧草稿', files: [['https://unused.invalid/file', name]]}], restore: true})});
    await new Promise(setImmediate);
    const restore = shadow.querySelector('[data-restore]');
    assert.equal(restore.hidden, false);
    assert.equal(state.textContent, '有可恢复的本机草稿');
    assert.equal(input.value, '答案仍在本机草稿中。'); // Offering restore must not overwrite typed text.
    await restore.onclick();
    assert.equal(input.value, '旧草稿');
    assert.equal(restore.hidden, true);
    assert.equal(counter.textContent, '暂无待加入附件 · 1 个需重新选择');
    const note = shadow.querySelector('small');
    assert.match(note.textContent, /重新选择/);
    shadow.activeElement = input;
    files.children[0].lastElementChild.run('click');
    assert.equal(shadow.activeElement, input); // Programmatic removal must not take unrelated focus.
    assert.equal(counter.textContent, '暂无待加入附件');
    assert.equal(note.textContent, '');

    const desktop = open(false, '旧答案');
    assert.match(desktop.shadow.innerHTML, />附件<\/button>/);
    assert.doesNotMatch(desktop.shadow.innerHTML, /data-editor-state|editor-actions|48px|review-note/);
    assert.equal(desktop.shadow.querySelector('textarea').value, '旧答案');
    console.log('Course editor: Android opt-in, review wording, attachment focus/restore and desktop invariance passed. No layout engine used.');
})().catch(error => { console.error(error); process.exitCode = 1; });
