(() => {
    const token = '__EASYDDL_DRAFT_TOKEN__';
    if (!document.body || window.__easyDdlAssignmentDraft === token) return;
    window.__easyDdlAssignmentDraft = token;

    const actions = 'button, a, input[type=submit], input[type=button], [role=button], [onclick]';
    const saveLabels = new Set(['暂时保存', '临时保存', '暂存', '提交', '提交作业']);
    const isSave = control => saveLabels.has((control.value || control.textContent || '').trim().replace(/\s+/g, ''));
    const attachmentButton = '.edui-for-attachment, .edui-for-insertfile';
    const question = '.questionLi, .question, [data-question-id]';
    const answers = 'textarea[name^=answer i], textarea[id^=answer i], textarea.answer, textarea[data-answer-editor]';
    const drafts = new Map();
    let wasDirty = false;
    let sending = false;
    let replay = null;
    let summaryTransfer = null;

    const changed = draft => draft.input.value !== draft.baseline || draft.files.length !== 0 || draft.uncommittedAttachments;
    const pending = () => [...drafts.values()].some(changed);
    const connectedDrafts = () => {
        install();
        return [...drafts.values()].filter(draft => draft.original.isConnected);
    };
    const canApply = (draft, text) => !changed(draft) && (!text || !draft.baseline.trim() || draft.baseline === text);
    Object.defineProperty(window, 'easyDdlDraft_' + token, {value: pending});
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
            showFiles(draft);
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
                    const response = await fetch(url, {credentials: 'omit', cache: 'no-store', redirect: 'error',
                        referrerPolicy: 'no-referrer', signal: controller ? controller.signal : undefined});
                    if (!response.ok) throw new Error('attachment');
                    const content = await response.blob();
                    selected.push(new File([content], name, {type: content.type}));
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
        Object.defineProperty(window, 'easyDdlNativeDraft_' + token, {value: (action, text, count) => {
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
        if (!wasDirty) return;
        event.preventDefault();
        event.returnValue = '';
    });

    function addFiles(draft, files) {
        for (const file of files) {
            if (!draft.files.some(previous => previous.name === file.name && previous.size === file.size
                    && previous.lastModified === file.lastModified)) draft.files.push(file);
        }
        draft.note.textContent = '';
        showFiles(draft);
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
                draft.files = draft.files.filter(value => value !== file);
                showFiles(draft);
            });
            row.append(name, remove);
            draft.list.append(row);
        }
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
              @media (pointer:coarse) {
                textarea { font-size:16px; resize:none; }
                button { min-height:44px; padding-inline:14px; }
              }
            </style>
            <section>
              <textarea aria-label="作答" placeholder="输入答案或拖入附件" spellcheck="false"></textarea>
              <button type="button">附件</button><input type="file" multiple hidden>
              <ul aria-label="待添加附件"></ul><small role="status"></small>
            </section>`;
        const section = shadow.querySelector('section');
        const input = shadow.querySelector('textarea');
        const picker = shadow.querySelector('input');
        const draft = {original, editor, baseline, input, files: [], list: shadow.querySelector('ul'), note: shadow.querySelector('small')};
        input.value = baseline;
        input.addEventListener('input', report);
        shadow.querySelector('button').addEventListener('click', () => picker.click());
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
        requestAnimationFrame(() => { scheduled = false; install(); });
    }).observe(document.body, {childList: true, subtree: true});

    function attachFiles(picker, files) {
        if (!picker.multiple && files.length !== 1) throw new Error('该作业一次只能添加一个附件。');
        const transfer = new DataTransfer();
        for (const file of files) transfer.items.add(file);
        picker.files = transfer.files;
        picker.dispatchEvent(new Event('input', {bubbles: true}));
        picker.dispatchEvent(new Event('change', {bubbles: true}));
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

    async function stageEditorFiles(draft) {
        const control = draft.original.querySelector(attachmentButton);
        if (!control) throw new Error('当前课程作业没有可用的附件入口。');
        const previous = new Set(editorFiles(draft).map(link => link.href));
        (control.querySelector('.edui-button-body') || control).click();
        for (let attempt = 0; attempt < 30; attempt++) {
            const picker = editorPicker(draft);
            if (picker) {
                const files = [...draft.files];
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
        const recorded = new Set(files.filter(file => added.some(link =>
            link.textContent.trim() === file.name || link.getAttribute('title') === file.name
            || link.hasAttribute('download') && link.getAttribute('download') === file.name)));
        draft.files = draft.files.filter(file => !recorded.has(file));
        draft.uncommittedAttachments = draft.uncommittedAttachments || recorded.size > 0;
        draft.staged = null;
        showFiles(draft);
    }

    function sendText(draft) {
        if (draft.input.value === draft.baseline) return;
        if (draft.editor) {
            const text = document.createElement('div');
            text.textContent = draft.input.value;
            const attachments = editorFiles(draft).map(link => link.outerHTML).join('<br>');
            draft.editor.setContent(text.innerHTML.replace(/\n/g, '<br>') + (attachments ? '<br>' + attachments : ''));
            draft.editor.sync();
        } else {
            draft.original.value = draft.input.value;
            for (const type of ['input', 'change']) draft.original.dispatchEvent(new Event(type, {bubbles: true}));
        }
    }

    document.addEventListener('click', async event => {
        const control = event.target.closest && event.target.closest(actions);
        if (!control || !isSave(control) || control === replay || !wasDirty) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        if (sending || !event.isTrusted) return;
        sending = true;
        let current;
        try {
            const draftsToSend = [...drafts.values()].filter(draft => changed(draft) && draft.original.isConnected);
            const pickers = new Map();
            for (const draft of draftsToSend) {
                current = draft;
                if (draft.staged && editorPicker(draft)) return;
                reconcileAttachments(draft);
                if (!draft.files.length) continue;
                if (draft.editor && draft.editor.container.querySelector(attachmentButton)) {
                    await stageEditorFiles(draft);
                    return;
                }
                const picker = formPicker(draft);
                if (!picker) throw new Error('当前课程作业没有可用的附件入口。');
                if (!picker.multiple && draft.files.length !== 1) throw new Error('该作业一次只能添加一个附件。');
                if ([...pickers.values()].includes(picker)) throw new Error('课程平台共用同一个附件入口，暂时无法分别添加这些文件。');
                pickers.set(draft, picker);
            }
            for (const draft of draftsToSend) {
                current = draft;
                if (draft.files.length) attachFiles(pickers.get(draft), draft.files);
                sendText(draft);
            }
            for (const draft of draftsToSend) {
                draft.baseline = draft.input.value;
                draft.files = [];
                draft.uncommittedAttachments = false;
                draft.note.textContent = '';
                showFiles(draft);
            }
            replay = control;
            control.click();
        } catch (error) {
            if (current) current.note.textContent = error.message || '暂时无法将草稿交给课程平台。';
        } finally {
            replay = null;
            sending = false;
        }
    }, true);
})();
