(() => {
    const requests = __EASYDDL_PREVIEW_REQUESTS__;
    const host = document.defaultView;
    if (!/\/(?:work|homework)\/(?:studentworklist|worklist|work-list|getworklist|listwork|list)(?:[./]|$)/i.test(location.pathname)) return null;
    if (!host || typeof host.AbortController !== 'function' || typeof host.TextDecoder !== 'function') return null;
    const ids = /^(courseid|clazzid|classid|cpi|workid|answerid|workanswerid|workrelationid|homeworkid)$/i;
    const identity = url => [...url.searchParams].filter(([key]) => ids.test(key) && key.toLowerCase() !== 'cpi')
        .map(([key, value]) => key.toLowerCase() + '=' + value).sort().join('&');
    const safe = candidate => {
        try {
            const reference = new URL(candidate.reference);
            const target = new URL(candidate.url);
            return target.origin === location.origin && reference.origin === target.origin && target.protocol === 'https:' &&
                !target.port && !target.username && !target.password && !target.hash &&
                /\/(?:work|homework)\/(?:detail|read|view)\/?$/i.test(target.pathname) &&
                identity(reference) === identity(target) &&
                [...target.searchParams].every(([key, value]) => ids.test(key) && /^[a-z0-9_-]{1,100}$/i.test(value)) &&
                [...target.searchParams.keys()].some(key => /^(workid|answerid|workanswerid|workrelationid|homeworkid)$/i.test(key));
        } catch (_) { return false; }
    };
    const accepted = requests.filter(safe).slice(0, 3);
    if (!accepted.length) return null;
    const token = JSON.stringify(accepted);
    const previous = host.__easyddlWorkPreviewJob;
    if (previous && previous.token === token) return previous.result || {pending: true};

    const job = {token, result: null};
    host.__easyddlWorkPreviewJob = job;
    const read = async candidate => {
        const controller = new host.AbortController();
        const timeout = host.setTimeout(() => controller.abort(), 2200);
        try {
            const response = await host.fetch(candidate.url, {method: 'GET', mode: 'same-origin', credentials: 'same-origin',
                redirect: 'error', cache: 'no-store', signal: controller.signal});
            const type = response.headers.get('content-type') || '';
            if (!response.ok || response.url !== candidate.url || !/^text\/html(?:\s*;|$)/i.test(type)
                || Number(response.headers.get('content-length')) > 780000 || !response.body) return null;
            const encoding = /charset\s*=\s*["']?([\w-]+)/i.exec(type);
            const decoder = new host.TextDecoder(encoding ? encoding[1] : 'utf-8');
            const reader = response.body.getReader();
            let size = 0, html = '';
            for (;;) {
                const part = await reader.read();
                if (part.done) break;
                size += part.value.byteLength;
                if (size > 780000) return null;
                html += decoder.decode(part.value, {stream: true});
            }
            html += decoder.decode();
            const template = document.createElement('template');
            template.innerHTML = html;
            const easyddlWorkPreview = {root: template.content, url: candidate.url};
            const work = __EASYDDL_PREVIEW_DETAIL__;
            return work ? {reference: candidate.reference, work} : null;
        } catch (_) {
            return null;
        } finally {
            host.clearTimeout(timeout);
            controller.abort();
        }
    };
    (async () => {
        const results = [];
        for (const candidate of accepted) {
            const work = await read(candidate);
            if (work) results.push(work);
        }
        job.result = {results};
    })();
    return {pending: true};
})()
