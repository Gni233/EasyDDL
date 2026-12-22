(() => {
    const token = '__EASYDDL_DRAFT_TOKEN__';
    if (!document.body || window.__easyDdlAssignmentDraft === token) return;
    window.__easyDdlAssignmentDraft = token;
    // This asset is shared. The desktop host keeps its current presentation.
    const androidLayout = '__EASYDDL_DRAFT_APPEARANCE__' === 'android';

    const actions = 'button, a, input[type=submit], input[type=button], [role=button], [onclick]';
    const saveLabels = new Set(['暂时保存', '临时保存', '暂存', '提交', '提交作业']);
    const actionLabel = control => (control.value || control.textContent || '').trim().replace(/\s+/g, '');
    const isSave = control => saveLabels.has(actionLabel(control));
    const formalStatus = '.submit-status, .submitStatus, [data-submission-status]';
    const feedbackFields = '[role=alert], [role=status], .layui-layer-content, .toast, .toast-message, .alert, .ui-dialog-content, ' + formalStatus;
    const attachmentButton = '.edui-for-attachment, .edui-for-insertfile';
    const missingAttachmentNote = '移除无法读取的附件后可重新选择。';
    const question = '.questionLi, .question, [data-question-id]';
    const answers = 'textarea[name^=answer i], textarea[id^=answer i], textarea.answer, textarea[data-answer-editor]';
    const drafts = new Map();
    let wasDirty = false;
    let sending = false;
    let replay = null;
    let summaryTransfer = null;
    let deliveredSummary = null;
    let confirmedSummary = '';
    let localPort = null;
    let desktopEditor = false;
    let submissionCheckpoint = null;
    let localQueue = Promise.resolve();
    let lastFocused = null;
    const localRefs = new WeakMap();
    let attempt = null;
    const waiting = new Map();

    const changed = draft => draft.input.value !== draft.baseline || draft.files.length !== 0
        || draft.textSent || draft.uploaded.size !== 0 || draft.picker != null
        || draft.missing.size !== 0 || draft.restored || draft.loadingFiles
        || deliveredSummary != null && deliveredSummary.draft === draft && confirmedSummary !== deliveredSummary.id;
    const pending = () => [...drafts.values()].some(changed);
    const connectedDrafts = () => {
        install();
        return [...drafts.values()].filter(draft => draft.original.isConnected);
    };
    const canApply = (draft, text) => !changed(draft) && (!text || !draft.baseline.trim() || draft.baseline === text);
    const localMessage = value => { if (localPort) localPort.postMessage(JSON.stringify(value)); };

    function editorIdentity(draft) {
        const form = draft.original;
        const question = form.closest('[data-question-id]');
        const field = form.getAttribute('name') || draft.editor && draft.editor.key || (form.id && !/^edui\d+$/i.test(form.id) ? form.id : '');
        return question ? 'question:' + question.getAttribute('data-question-id') + '/' + (field || '')
            : field ? 'field:' + field : '';
    }

    function slotFor(draft) {
        const editors = [...drafts.values()].filter(value => value.original.isConnected);
        if (!editors.includes(draft)) return '';
        const key = editorIdentity(draft);
        if (key && editors.filter(value => editorIdentity(value) === key).length === 1) return key;
        return editors.length === 1 ? 'single' : '';
    }

    function backup(draft, acknowledged = false, checkpoint = null) {
        if ((!localPort && !desktopEditor) || draft.loadingFiles) return;
        const slot = slotFor(draft);
        if (!slot) return;
        if (desktopEditor) {
            const summary = deliveredSummary && deliveredSummary.draft === draft ? deliveredSummary.id : '';
            desktopMessage({edit: slot, baseline: draft.baseline, text: draft.input.value,
                refs: [...draft.missing.keys()], count: draft.files.length, acknowledged, summary, checkpoint}, draft.files);
            return;
        }
        const refs = draft.files.map(file => localRefs.get(file)).filter(Boolean);
        const complete = refs.length === draft.files.length;
        refs.push(...draft.missing.keys());
        localMessage({edit: slot, baseline: draft.baseline, text: draft.input.value, refs, complete, acknowledged, checkpoint});
    }

    function desktopMessage(value, files = []) {
        const host = window.chrome.webview;
        const message = token + ':editor:' + JSON.stringify(value);
        if (!files.length) host.postMessage(message);
        else {
            try { host.postMessageWithAdditionalObjects(message, files); }
            catch { host.postMessage(token + ':editor:' + JSON.stringify({unavailable: value.edit})); }
        }
    }

    function submissionMessage(value) {
        if (localPort) localMessage(value);
        else desktopMessage(value);
    }

    function acceptSubmission(value) {
        if (submissionCheckpoint && submissionCheckpoint.id === value.id) submissionCheckpoint.accept(value.ready === true);
    }

    async function prepareSubmit(sent, before) {
        const slots = sent.map(({draft}) => slotFor(draft));
        if (slots.some(slot => !slot) || new Set(slots).size !== slots.length) return null;
        const id = [...crypto.getRandomValues(new Uint8Array(16))].map(value => value.toString(16).padStart(2, '0')).join('');
        const ready = await new Promise(resolve => {
            const timer = setTimeout(() => {
                submissionCheckpoint = null;
                resolve(false);
            }, 450);
            submissionCheckpoint = {id, accept(result) { clearTimeout(timer); submissionCheckpoint = null; resolve(result); }};
            for (const {draft} of sent) backup(draft, false, id);
            submissionMessage({prepareSubmit: id, slots, before});
        });
        if (!ready) submissionMessage({cancelSubmit: id});
        return ready === null ? false : ready ? id : null;
    }

    function cancelSubmit(id) {
        if (id) submissionMessage({cancelSubmit: id});
    }

    async function offerDesktopDraft(edit) {
        let draft;
        for (let attempt = 0; attempt < 12 && !draft; attempt++) {
            install();
            draft = editorFor(edit.slot);
            if (!draft) await new Promise(resolve => setTimeout(resolve, 250));
        }
        if (!draft) {
            desktopMessage({unmatched: true});
            return;
        }
        const restore = () => {
            if (draft.loadingFiles || slotFor(draft) !== edit.slot) return;
            draft.desktopRestore = edit.id;
            draft.loadingFiles = true;
            draft.input.readOnly = true;
            desktopMessage({restore: edit.id});
        };
        if (changed(draft) || draft.baseline !== edit.baseline && draft.baseline !== edit.text) {
            draft.restore.hidden = false;
            draft.restore.onclick = restore;
        } else restore();
    }

    async function localFile(url, name, signal) {
        const response = await fetch(url, {credentials: 'omit', cache: 'no-store', redirect: 'error', referrerPolicy: 'no-referrer', signal});
        if (!response.ok) throw new Error('attachment');
        const content = await response.blob();
        const file = new File([content], name, {type: content.type});
        localRefs.set(file, url);
        return file;
    }

    function editorFor(slot) {
        if (slot) return [...drafts.values()].find(draft => slotFor(draft) === slot);
        return lastFocused && slotFor(lastFocused) ? lastFocused : connectedDrafts().length === 1 ? connectedDrafts()[0] : null;
    }

    async function receiveLocal(event) {
        let payload;
        try { payload = JSON.parse(event.data); } catch { return; }
        if (payload.submitPrepared) {
            acceptSubmission(payload.submitPrepared);
            return;
        }
        const saved = payload.restore === true;
        for (const edit of payload.edits || []) {
            install();
            let draft = editorFor(edit.slot);
            if (saved) for (let attempt = 0; !draft && attempt < 6; attempt++) {
                await new Promise(resolve => setTimeout(resolve, 400));
                install();
                draft = editorFor(edit.slot);
            }
            if (!draft) {
                localMessage({unmatched: true});
                continue;
            }
            const apply = async () => {
                if (draft.loadingFiles) return;
                draft.loadingFiles = Boolean(edit.files && edit.files.length);
                if (saved) {
                    draft.input.value = edit.text;
                    draft.restored = true;
                    draft.restore.hidden = true;
                }
                showLocalEditorStatus(draft);
                for (const [url, name] of edit.files || []) {
                    try { draft.files.push(await localFile(url, name)); }
                    catch { draft.missing.set(url, name); }
                }
                draft.loadingFiles = false;
                draft.note.textContent = draft.missing.size ? missingAttachmentNote : '';
                showFiles(draft);
                backup(draft);
            };
            if (saved && (changed(draft) || draft.baseline !== edit.baseline && draft.baseline !== edit.text)) {
                draft.restore.hidden = false;
                draft.restore.onclick = apply;
                showLocalEditorStatus(draft);
            } else await apply();
        }
    }

    window.addEventListener('message', event => {
        if (event.data !== 'EasyDDL local editor ' + token + ' ' + location.href || event.ports.length !== 1 || localPort) return;
        localPort = event.ports[0];
        localPort.onmessage = event => {
            localQueue = localQueue.then(() => receiveLocal(event)).catch(() => localMessage({unmatched: true}));
        };
        localMessage({ready: true});
    });
    Object.defineProperty(window, 'easyDdlDropSlot_' + token, {value: (x, y) => {
        if (!localPort) return '';
        const target = document.elementFromPoint(x / devicePixelRatio, y / devicePixelRatio);
        const draft = [...drafts.values()].find(value => value.container === target || value.container.contains(target));
        return draft ? slotFor(draft) : '';
    }});
    Object.defineProperty(window, 'easyDdlDraft_' + token, {value: pending});
    Object.defineProperty(window, 'easyDdlConfirmedSummary_' + token, {value: () => confirmedSummary});
    Object.defineProperty(window, 'easyDdlCancelSummary_' + token, {value: id => {
        if (!summaryTransfer || summaryTransfer.id !== id) return false;
        if (summaryTransfer.result === true) return true;
        if (summaryTransfer.controller) summaryTransfer.controller.abort();
        summaryTransfer = null;
        return false;
    }});
    Object.defineProperty(window, 'easyDdlSummaryAnswer_' + token, {value: (address, text, files = [], id) => {
        if (location.href !== address || typeof text !== 'string' || (!text && !files.length)) return false;
        if (summaryTransfer && summaryTransfer.id === id) return summaryTransfer.result;
        const connected = connectedDrafts();
        if (!connected.length) return null;
        if (connected.length !== 1 || !canApply(connected[0], text)) return false;
        const draft = connected[0];
        const apply = selected => {
            if (text) draft.input.value = text;
            draft.files.push(...selected);
            if (id) deliveredSummary = {id, draft};
            showFiles(draft);
            backup(draft);
            draft.input.scrollIntoView({block: 'nearest'});
        };
        if (!files.length) {
            apply([]);
            if (id) summaryTransfer = {id, result: true};
            return true;
        }
        if (summaryTransfer && summaryTransfer.controller) summaryTransfer.controller.abort();
        const controller = typeof AbortController === 'function' ? new AbortController() : null;
        const transfer = {id, result: 'loading', controller};
        summaryTransfer = transfer;
        (async () => {
            try {
                const selected = [];
                for (const [url, name] of files) {
                    selected.push(await localFile(url, name, controller ? controller.signal : undefined));
                }
                if (summaryTransfer !== transfer || location.href !== address) return;
                const current = connectedDrafts();
                if (current.length !== 1 || current[0] !== draft || !canApply(draft, text)) {
                    transfer.result = false;
                    return;
                }
                apply(selected);
                transfer.result = true;
            } catch {
                transfer.result = 'attachments';
            }
        })();
        return transfer.result;
    }});
    if (window.chrome && window.chrome.webview) {
        Object.defineProperty(window, 'easyDdlDesktopEditor_' + token, {value: (action, value) => {
            if (action === 'submitPrepared') {
                acceptSubmission(value);
                return true;
            }
            if (action === 'offer') {
                desktopEditor = true;
                for (const edit of value) offerDesktopDraft(edit);
                return true;
            }
            const draft = editorFor(value.slot);
            if (!draft || draft.desktopRestore !== value.id) return false;
            if (action === 'picker') {
                if (!draft.bridgePicker) {
                    draft.bridgePicker = document.createElement('input');
                    draft.bridgePicker.type = 'file';
                    draft.bridgePicker.multiple = true;
                    draft.bridgePicker.hidden = true;
                    draft.input.parentNode.append(draft.bridgePicker);
                }
                draft.bridgePicker.value = '';
                return draft.bridgePicker;
            }
            if (action !== 'apply' && action !== 'failed') return false;
            const files = draft.bridgePicker ? [...draft.bridgePicker.files] : [];
            if (draft.bridgePicker) draft.bridgePicker.value = '';
            draft.loadingFiles = false;
            draft.input.readOnly = false;
            draft.desktopRestore = null;
            if (action === 'failed' || files.length !== value.count) {
                draft.note.textContent = '本机草稿仍保留，可以重新打开这项作业。';
                return false;
            }
            draft.input.value = value.text;
            draft.restored = true;
            draft.restore.hidden = true;
            draft.files = files;
            draft.missing = new Map(value.missing);
            draft.note.textContent = draft.missing.size ? missingAttachmentNote : '';
            showFiles(draft);
            return true;
        }});
        Object.defineProperty(window, 'easyDdlNativeDraft_' + token, {value: (action, text, count, id) => {
            const connected = connectedDrafts();
            if (connected.length !== 1) return null;
            const draft = connected[0];
            if (!canApply(draft, text)) return false;
            if (action === 'picker') {
                if (!draft.bridgePicker) {
                    draft.bridgePicker = document.createElement('input');
                    draft.bridgePicker.type = 'file';
                    draft.bridgePicker.multiple = true;
                    draft.bridgePicker.hidden = true;
                    draft.input.parentNode.append(draft.bridgePicker);
                }
                draft.bridgePicker.value = '';
                return draft.bridgePicker;
            }
            const files = draft.bridgePicker ? draft.bridgePicker.files : [];
            if (action !== 'apply' || files.length !== count) return false;
            if (text) draft.input.value = text;
            if (id) deliveredSummary = {id, draft};
            addFiles(draft, files);
            if (draft.bridgePicker) draft.bridgePicker.value = '';
            draft.input.scrollIntoView({block: 'nearest'});
            return true;
        }});
    }
    function report() {
        const dirty = pending();
        if (dirty === wasDirty) return;
        wasDirty = dirty;
        if (window.chrome && window.chrome.webview) window.chrome.webview.postMessage(token + (dirty ? ':dirty' : ':clean'));
    }

    window.addEventListener('beforeunload', event => {
        observeResult();
        if (!wasDirty) return;
        if (replay || attempt && attempt.allowNavigation && Date.now() < attempt.until
                && attempt.sent.every(value => stillMatches(value))) return;
        event.preventDefault();
        event.returnValue = '';
    });

    const platformAlert = window.alert;
    window.alert = function (message) {
        if (attempt) {
            const result = resultLabel(normalizeFeedback(message));
            if (result === 'failed' || result === attempt.action) completeAttempt(attempt, result);
        }
        return platformAlert.apply(window, arguments);
    };

    function addFiles(draft, files) {
        for (const file of files) {
            if (!draft.files.some(previous => previous.name === file.name && previous.size === file.size
                    && previous.lastModified === file.lastModified)) draft.files.push(file);
        }
        draft.note.textContent = '';
        showFiles(draft);
        backup(draft);
    }

    function showLocalEditorStatus(draft) {
        if (!androidLayout) return;
        // This is a presentation of editor state, not a claim that backup or submission succeeded.
        const state = draft.loadingFiles ? '正在读取草稿附件…'
            : !draft.restore.hidden ? '有可恢复的本机草稿'
            : draft.restored || draft.input.value !== draft.baseline || draft.files.length || draft.missing.size
                ? '本机草稿 · 未确认提交'
                : draft.baseline ? '平台原有答案 · 未修改' : '尚未填写';
        if (draft.editorState.textContent !== state) draft.editorState.textContent = state;
        const available = draft.files.length;
        const missing = draft.missing.size;
        const counters = (available ? available + ' 个待加入' : '暂无待加入附件')
            + (missing ? ' · ' + missing + ' 个需重新选择' : '');
        if (draft.attachmentState.textContent !== counters) draft.attachmentState.textContent = counters;
    }

    function refreshAttachmentsAfterRemoval(draft, control, index) {
        // Only move focus if this Android editor removed its currently focused control.
        const moveFocus = androidLayout && draft.shadow.activeElement === control;
        showFiles(draft);
        if (moveFocus) {
            const targetRow = draft.list.children[Math.min(index, draft.list.children.length - 1)];
            const target = targetRow?.lastElementChild || draft.addAttachment;
            target.focus({preventScroll: true});
        }
        backup(draft);
    }

    function showFiles(draft) {
        draft.list.textContent = '';
        for (const file of draft.files) {
            const row = document.createElement('li');
            const name = document.createElement('span');
            name.textContent = file.name;
            const remove = document.createElement('button');
            remove.type = 'button';
            remove.textContent = '移除';
            remove.setAttribute('aria-label', '移除 ' + file.name);
            remove.addEventListener('click', () => {
                const index = Array.prototype.indexOf.call(draft.list.children, row);
                draft.files = draft.files.filter(value => value !== file);
                refreshAttachmentsAfterRemoval(draft, remove, index);
            });
            row.append(name, remove);
            draft.list.append(row);
        }
        for (const [ref, name] of draft.missing) {
            const row = document.createElement('li');
            const label = document.createElement('span');
            label.textContent = name + ' · 需重新选择';
            if (androidLayout) row.dataset.unavailable = '';
            const remove = document.createElement('button');
            remove.type = 'button';
            remove.textContent = '移除';
            remove.addEventListener('click', () => {
                const index = Array.prototype.indexOf.call(draft.list.children, row);
                draft.missing.delete(ref);
                if (androidLayout && !draft.missing.size && draft.note.textContent === missingAttachmentNote) {
                    draft.note.textContent = '';
                }
                refreshAttachmentsAfterRemoval(draft, remove, index);
            });
            row.append(label, remove);
            draft.list.append(row);
        }
        showLocalEditorStatus(draft);
        report();
    }

    function addEditor(original, editor) {
        if (drafts.has(original)) return;
        const body = editor && editor.body;
        if (editor && !body) return;
        const baseline = editor ? body.innerText.trimEnd() : original.value;
        const container = document.createElement('div');
        container.className = 'easyddl-answer-draft';
        const shadow = container.attachShadow({mode: 'closed'});
        shadow.innerHTML = `
            <style>
              :host { display:block; color-scheme:light dark; font:14px "Microsoft YaHei UI", sans-serif; }
              section { box-sizing:border-box; border:1px solid #c8c8c8; border-color:color-mix(in srgb, CanvasText 17%, Canvas);
                        border-radius:12px; padding:10px 12px; color:inherit; color:CanvasText; background:Canvas; }
              section:focus-within, section[data-drop] { border-color:color-mix(in srgb, CanvasText 48%, Canvas); }
              textarea { box-sizing:border-box; display:block; width:100%; min-height:114px; padding:5px 2px;
                         resize:vertical; border:0; outline:0; font:inherit; color:inherit; background:transparent; }
              button { border:0; border-radius:7px; padding:6px 10px; cursor:pointer; font:inherit; color:inherit;
                       background:rgba(128,128,128,.12); background:color-mix(in srgb, CanvasText 7%, Canvas); }
              button:hover { background:color-mix(in srgb, CanvasText 13%, Canvas); }
              ul { list-style:none; margin:0; padding:0; }
              li { padding-top:6px; display:flex; align-items:center; justify-content:space-between; gap:10px; }
              li span { overflow-wrap:anywhere; }
              small:empty { display:none; }
              small { display:block; padding-top:7px; color:color-mix(in srgb, CanvasText 75%, Canvas); }
              ${androidLayout ? `
                :host { min-inline-size:0; max-inline-size:100%; font-size:1rem; line-height:1.45; }
                section { margin-block:.875rem; padding:.75rem; }
                h2, h3 { margin:0; font-size:1em; font-weight:600; line-height:1.3; }
                .state { margin:.2rem 0 0; font-size:.82em; overflow-wrap:anywhere;
                         color:color-mix(in srgb, CanvasText 74%, Canvas); }
                textarea { min-block-size:8rem; margin:.6rem 0 .8rem; padding:.5rem; font-size:max(1rem,16px);
                           border:1px solid color-mix(in srgb, CanvasText 23%, Canvas); border-radius:8px; }
                textarea:focus-visible, button:focus-visible { outline:2px solid Highlight; outline-offset:2px; }
                .attachment-area { border-block-start:1px solid color-mix(in srgb, CanvasText 18%, Canvas); padding-block-start:.65rem; }
                .editor-actions { display:flex; flex-wrap:wrap; gap:.38rem; margin-block:.45rem; min-inline-size:0; }
                button { box-sizing:border-box; max-inline-size:100%; min-block-size:48px;
                         white-space:normal; overflow-wrap:anywhere; line-height:1.25; }
                [hidden] { display:none !important; }
                li { display:grid; grid-template-columns:minmax(0, 1fr) minmax(48px, auto);
                     align-items:center; gap:.5rem; padding-block:.25rem;
                     border-block-start:1px solid color-mix(in srgb, CanvasText 14%, Canvas); }
                li span { min-inline-size:0; }
                li[data-unavailable] span { font-weight:600; }
                small { font-size:.82em; overflow-wrap:anywhere; }
                .review { margin:.55rem 0 0; }
              ` : ''}
              @media (pointer:coarse) {
                textarea { font-size:${androidLayout ? 'max(1rem,16px)' : '16px'}; resize:none; }
                button { min-height:${androidLayout ? '48px' : '44px'}; padding-inline:14px; }
              }
            </style>
            <section>
              ${androidLayout ? '<h2>作答草稿</h2><p class="state" data-editor-state role="status"></p>' : ''}
              <textarea aria-label="作答"${androidLayout ? ' aria-describedby="review-note"' : ''}
                        placeholder="输入答案或拖入附件" spellcheck="false"></textarea>
              ${androidLayout ? '<div class="attachment-area"><h3>附件</h3><p class="state" data-attachment-state role="status"></p><div class="editor-actions">' : ''}
              <button type="button">${androidLayout ? '添加附件' : '附件'}</button><button type="button" hidden data-restore>恢复本机草稿</button><input type="file" multiple hidden>
              ${androidLayout ? '</div>' : ''}
              <ul aria-label="待添加附件"></ul>
              ${androidLayout ? '<p id="review-note" class="state review">提交前核对答案和附件，再使用课程平台的提交按钮。以平台确认的结果为准。</p>' : ''}
              <small role="status"></small>
              ${androidLayout ? '</div>' : ''}
            </section>`;
        const section = shadow.querySelector('section');
        const input = shadow.querySelector('textarea');
        const picker = shadow.querySelector('input');
        const addAttachment = shadow.querySelector('button');
        const draft = {original, editor, container, shadow, addAttachment, baseline, markup: editor ? body.innerHTML : null, input, files: [],
            restore: shadow.querySelector('[data-restore]'), missing: new Map(), uploaded: new Map(),
            list: shadow.querySelector('ul'), note: shadow.querySelector('small'),
            editorState: shadow.querySelector('[data-editor-state]'), attachmentState: shadow.querySelector('[data-attachment-state]')};
        input.value = baseline;
        showLocalEditorStatus(draft);
        input.addEventListener('focus', () => { lastFocused = draft; });
        input.addEventListener('input', () => { showLocalEditorStatus(draft); report(); backup(draft); });
        addAttachment.addEventListener('click', event => {
            const slot = slotFor(draft);
            if (localPort && slot) {
                if (event.isTrusted) localMessage({pick: slot});
            } else picker.click();
        });
        picker.addEventListener('change', () => {
            addFiles(draft, picker.files);
            picker.value = '';
        });
        for (const type of ['input', 'change', 'keydown', 'keyup']) {
            shadow.addEventListener(type, event => event.stopPropagation());
        }
        section.addEventListener('dragover', event => {
            if (!event.dataTransfer.types.includes('Files')) return;
            event.preventDefault();
            event.stopPropagation();
            event.dataTransfer.dropEffect = 'copy';
            section.setAttribute('data-drop', '');
        });
        section.addEventListener('dragleave', event => {
            if (!section.contains(event.relatedTarget)) section.removeAttribute('data-drop');
        });
        section.addEventListener('drop', event => {
            if (!event.dataTransfer.files.length && !event.dataTransfer.types.includes('Files')) return;
            event.preventDefault();
            event.stopPropagation();
            section.removeAttribute('data-drop');
            addFiles(draft, event.dataTransfer.files);
        });
        drafts.set(original, draft);
        original.before(container);
        // Keep the official controller, field names and handlers available for the explicit save/submit action.
        original.style.setProperty('display', 'none', 'important');
    }

    function install() {
        if (![...document.querySelectorAll(actions)].some(isSave)) return;
        for (const editor of Object.values((window.UE && window.UE.instants) || {})) {
            if (editor.container && editor.container.isConnected && typeof editor.setContent === 'function') addEditor(editor.container, editor);
        }
        for (const field of document.querySelectorAll(answers)) {
            if (field.getClientRects().length && !field.readOnly && !field.disabled && !field.closest('.edui-editor')) addEditor(field, null);
        }
    }
    install();
    let scheduled = false;
    new MutationObserver(() => {
        if (scheduled) return;
        scheduled = true;
        requestAnimationFrame(() => { scheduled = false; install(); observeResult(); });
    }).observe(document.body, {childList: true, subtree: true, characterData: true, attributes: true,
        attributeFilter: ['class', 'hidden', 'aria-hidden', 'style', 'data-submission-status']});

    function attachFiles(picker, files, notify = true) {
        if (!picker.multiple && files.length > 1) throw new Error('该作业一次只能添加一个附件。');
        if (sameFiles([...picker.files], files)) return;
        const transfer = new DataTransfer();
        for (const file of files) transfer.items.add(file);
        picker.files = transfer.files;
        if (notify) {
            picker.dispatchEvent(new Event('input', {bubbles: true}));
            picker.dispatchEvent(new Event('change', {bubbles: true}));
        }
    }

    function formPicker(draft) {
        const root = draft.original.closest(question) || draft.original.closest('form');
        const form = draft.original.closest('form');
        if (!root || !form || form.enctype !== 'multipart/form-data') return null;
        const inputs = [...root.querySelectorAll('input[type=file]')].filter(input => input.name && !input.disabled && input.form === form);
        return inputs.length === 1 ? inputs[0] : null;
    }

    function editorPicker(draft) {
        const ui = draft.editor && draft.editor.ui;
        const attachment = ui && ui._dialogs && ui._dialogs.attachment;
        const dialog = attachment && document.getElementById(attachment.id);
        const frames = dialog ? dialog.querySelectorAll('iframe') : document.querySelectorAll('.edui-dialog iframe');
        for (const frame of frames) {
            if (!frame.getClientRects().length || getComputedStyle(frame).visibility !== 'visible') continue;
            try {
                const page = frame.contentDocument;
                if (!/\/dialogs\/attachment\/attachment\.html$/i.test(new URL(page.URL).pathname)) continue;
                const input = page.querySelector('#filePickerReady input[type=file], #filePickerBlock input[type=file], #filePicker input[type=file]');
                if (input && !input.disabled) return input;
            } catch { /* The official editor owns the dialog. */ }
        }
        return null;
    }

    const editorFiles = draft => draft.editor
        ? [...draft.editor.body.querySelectorAll('a[href]')].filter(link =>
            /^(https?:|\/)/i.test(link.getAttribute('href')) && !link.getAttribute('href').startsWith('//'))
        : [];

    async function stageEditorFiles(draft, files) {
        const control = draft.original.querySelector(attachmentButton);
        if (!control) throw new Error('当前课程作业没有可用的附件入口。');
        const previous = new Set(editorFiles(draft).map(link => link.href));
        (control.querySelector('.edui-button-body') || control).click();
        for (let attempt = 0; attempt < 30; attempt++) {
            const picker = editorPicker(draft);
            if (picker) {
                attachFiles(picker, files);
                draft.note.textContent = '在课程平台的附件窗口完成上传和确认，然后再次保存或提交。';
                draft.staged = {files, previous};
                return;
            }
            await new Promise(resolve => setTimeout(resolve, 100));
        }
        throw new Error('课程平台的附件窗口未打开，草稿和文件仍保留在这里。');
    }

    function reconcileAttachments(draft) {
        if (!draft.staged) return;
        const {files, previous} = draft.staged;
        const added = editorFiles(draft).filter(link => !previous.has(link.href));
        const remaining = new Set(added);
        for (const file of files) {
            const matches = [...remaining].filter(link => link.textContent.trim() === file.name || link.getAttribute('title') === file.name
                || link.getAttribute('download') === file.name);
            if (matches.length !== 1) continue;
            const link = matches[0];
            remaining.delete(link);
            draft.uploaded.set(file, link.href);
        }
        draft.staged = null;
    }

    function sendText(draft) {
        const value = draft.input.value;
        const writing = value !== draft.baseline || draft.textSent;
        if (draft.editor) {
            const removed = new Set([...draft.uploaded].filter(([file]) => !draft.files.includes(file)).map(([, href]) => href));
            const kept = editorFiles(draft).filter(link => !removed.has(link.href));
            if (writing) {
                const text = document.createElement('div');
                text.textContent = value;
                if (value === draft.baseline) text.innerHTML = draft.markup;
                const existing = new Set([...text.querySelectorAll('a[href]')].map(link => link.href));
                const attachments = kept.filter(link => !existing.has(link.href)).map(link => link.outerHTML).join('<br>');
                const markup = value === draft.baseline ? text.innerHTML : text.innerHTML.replace(/\n/g, '<br>');
                draft.editor.setContent(markup + (attachments ? '<br>' + attachments : ''));
                draft.editor.sync();
            } else if (removed.size) {
                for (const link of editorFiles(draft)) if (removed.has(link.href)) link.remove();
                draft.editor.sync();
            }
        } else if (writing) {
            draft.original.value = value;
            for (const type of ['input', 'change']) draft.original.dispatchEvent(new Event(type, {bubbles: true}));
        }
        draft.textSent = writing;
    }

    const sameFiles = (left, right) => left.length === right.length && left.every((file, index) => file === right[index]);
    const stillMatches = ({draft, text, files}) => draft.input.value === text && sameFiles(draft.files, files);
    const sameAttempt = (left, right) => left.length === right.length && left.every(({draft, text, files}, index) =>
        draft === right[index].draft && text === right[index].text && sameFiles(files, right[index].files));

    const normalizeFeedback = text => String(text || '').trim().replace(/[\s。！!]+/g, '');

    function resultLabel(text, formal = false) {
        if (/^(?:暂时保存|临时保存|暂存|保存)成功$/.test(text)) return 'save';
        if (/^(?:作业)?提交(?:作业)?成功$/.test(text) || formal && /^(?:已提交|待批阅|已批阅|待互评)$/.test(text)) return 'submit';
        if (/^(?:(?:暂存|保存|提交)(?:失败|未成功)|网络(?:错误|异常|连接失败))/.test(text)) return 'failed';
        return '';
    }

    function signals() {
        const results = new Map();
        for (const node of document.querySelectorAll(feedbackFields)) {
            if (!node.getClientRects().length || getComputedStyle(node).visibility !== 'visible' || node.closest('[aria-hidden=true]')) continue;
            const text = normalizeFeedback(node.innerText);
            const result = resultLabel(text, node.matches(formalStatus));
            if (result) results.set(node, {result, text});
        }
        return results;
    }

    function completeAttempt(current, result) {
        if (attempt !== current) return;
        cancelSubmit(current.checkpoint);
        clearTimeout(current.timer);
        attempt = null;
        const previous = waiting.get(current.action);
        const matched = result === current.action && (!previous || sameAttempt(previous, current.sent));
        if (result === current.action) waiting.delete(current.action);
        else if (result === 'unknown' && !previous) waiting.set(current.action, current.sent);
        for (const value of current.sent) {
            const {draft, text, files, markup} = value;
            if (matched) {
                if (deliveredSummary && deliveredSummary.draft === draft && confirmedSummary !== deliveredSummary.id) {
                    confirmedSummary = deliveredSummary.id;
                    if (window.chrome && window.chrome.webview) window.chrome.webview.postMessage(token + ':confirmed:' + confirmedSummary);
                }
                draft.baseline = text;
                draft.markup = markup;
                draft.textSent = false;
                draft.restored = false;
                draft.files = draft.files.filter(file => !files.includes(file));
                draft.uploaded.clear();
                if (draft.picker && sameFiles([...draft.picker.field.files], draft.picker.applied)) {
                    attachFiles(draft.picker.field, draft.picker.original, false);
                }
                draft.picker = null;
                draft.note.textContent = '';
                showFiles(draft);
                backup(draft, true);
            } else {
                draft.note.textContent = result === 'failed' ? '课程平台未确认成功，草稿仍保留。'
                    : '暂未确认结果，草稿仍保留。';
            }
        }
    }

    function expireAttempt(current) {
        if (attempt !== current) return;
        cancelSubmit(current.checkpoint);
        current.expired = true;
        current.allowNavigation = false;
        for (const value of current.sent) value.draft.note.textContent = '暂未确认结果，草稿仍保留。';
    }

    function observeResult() {
        const current = attempt;
        if (!current) return;
        const fresh = [...signals()].filter(([node, outcome]) => {
            const previous = current.before.get(node);
            return !previous || previous.text !== outcome.text;
        });
        if (fresh.some(([, outcome]) => outcome.result === 'failed')) completeAttempt(current, 'failed');
        else if (fresh.some(([, outcome]) => outcome.result === current.action)) completeAttempt(current, current.action);
    }

    document.addEventListener('invalid', event => {
        if (attempt && (!attempt.form || attempt.form === event.target.form)) completeAttempt(attempt, 'failed');
    }, true);
    function interruptNavigation(event) {
        if (!event.isTrusted) return;
        if (submissionCheckpoint) submissionCheckpoint.accept(null);
        if (!attempt) return;
        attempt.allowNavigation = false;
        cancelSubmit(attempt.checkpoint);
    }
    document.addEventListener('pointerdown', interruptNavigation, true);
    document.addEventListener('keydown', interruptNavigation, true);

    document.addEventListener('click', event => {
        const control = event.target.closest && event.target.closest(actions);
        if (!control || !isSave(control) || control === replay || !wasDirty) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        if (event.isTrusted) sendAnswer(control);
    }, true);

    const actionType = control => actionLabel(control).startsWith('提交') ? 'submit' : 'save';
    Object.defineProperty(window, 'easyDdlSendAnswer_' + token, {value: (address, id, action) => {
        if (address !== location.href || !id || !deliveredSummary || deliveredSummary.id !== id
                || confirmedSummary === id || !wasDirty || sending || attempt && !attempt.expired) return false;
        const candidates = [...document.querySelectorAll(actions)].filter(control => isSave(control)
            && actionType(control) === action && control.getClientRects().length
            && !control.matches(':disabled,[aria-disabled="true"]') && !control.closest('[aria-hidden="true"]')
            && getComputedStyle(control).visibility === 'visible');
        if (candidates.length !== 1) return false;
        sendAnswer(candidates[0]);
        return true;
    }});

    async function sendAnswer(control) {
        if (sending || attempt && !attempt.expired) return;
        if (attempt) completeAttempt(attempt, 'unknown');
        sending = true;
        let current;
        let checkpoint = null;
        try {
            const draftsToSend = [...drafts.values()].filter(draft => changed(draft) && draft.original.isConnected);
            const pickers = new Map();
            for (const draft of draftsToSend) {
                current = draft;
                if (draft.loadingFiles) throw new Error('附件仍在准备中。');
                if (draft.missing.size) throw new Error('请移除或重新选择无法读取的附件。');
                if (draft.staged && editorPicker(draft)) return;
                reconcileAttachments(draft);
                if (draft.editor && draft.editor.container.querySelector(attachmentButton)) {
                    const links = new Set(editorFiles(draft).map(link => link.href));
                    const toUpload = draft.files.filter(file => !links.has(draft.uploaded.get(file)));
                    if (toUpload.length) {
                        await stageEditorFiles(draft, toUpload);
                        return;
                    }
                    continue;
                }
                if (!draft.files.length && !draft.picker) continue;
                const picker = draft.picker ? draft.picker.field : formPicker(draft);
                if (!picker) throw new Error('当前课程作业没有可用的附件入口。');
                if (!picker.multiple && draft.files.length > 1) throw new Error('该作业一次只能添加一个附件。');
                if ([...pickers.values()].includes(picker)) throw new Error('课程平台共用同一个附件入口，暂时无法分别添加这些文件。');
                pickers.set(draft, picker);
            }
            const action = actionType(control);
            const canCheckpoint = action === 'submit' && (localPort || desktopEditor) && !waiting.has(action);
            let statusAtClick = null;
            if (canCheckpoint && typeof easyDdlReadCourseSubmission === 'function') {
                try { statusAtClick = easyDdlReadCourseSubmission(); } catch { }
            }
            const before = signals();
            for (const draft of draftsToSend) {
                current = draft;
                const field = pickers.get(draft);
                if (field) {
                    if (!draft.picker) draft.picker = {field, original: [...field.files]};
                    attachFiles(field, draft.files.length ? draft.files : draft.picker.original);
                    draft.picker.applied = [...field.files];
                }
                sendText(draft);
            }
            const sent = draftsToSend.map(draft => ({draft, text: draft.input.value, files: [...draft.files],
                markup: draft.editor ? draft.editor.body.innerHTML : null}));
            if (!sent.length) return;
            if (canCheckpoint) checkpoint = await prepareSubmit(sent, statusAtClick);
            if (checkpoint === false) return;
            if (!control.isConnected || sent.some(value => !stillMatches(value))) {
                cancelSubmit(checkpoint);
                for (const {draft} of sent) draft.note.textContent = '作答内容已改变，请重新确认提交。';
                return;
            }
            const active = {action, before, sent, form: control.form || control.closest('form'), allowNavigation: true,
                until: Date.now() + 7000, checkpoint};
            attempt = active;
            for (const value of sent) value.draft.note.textContent = '等待课程平台确认…';
            active.timer = setTimeout(() => expireAttempt(active), 7000);
            report();
            replay = control;
            control.click();
            observeResult();
        } catch (error) {
            if (attempt) completeAttempt(attempt, 'failed');
            else cancelSubmit(checkpoint);
            if (current) current.note.textContent = error.message || '暂时无法将草稿交给课程平台。';
        } finally {
            replay = null;
            sending = false;
        }
    }
})();
