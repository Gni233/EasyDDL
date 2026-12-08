(action => {
    const here = new URL(location.href);
    const isStudy = url => url.protocol === 'https:' && !url.port && !url.username && !url.password &&
        (url.hostname === 'chaoxing.com' || url.hostname.endsWith('.chaoxing.com') ||
            ['mooc.ucas.edu.cn', 'mooc.mooc.ucas.edu.cn'].includes(url.hostname)) &&
        !/^(passport\d*|sso|cas)\./i.test(url.hostname) && !/login|signin|passport|captcha/i.test(url.pathname);
    if (!isStudy(here)) return null;

    const clean = value => (value || '').replace(/\s+/g, ' ').trim();
    const visible = node => node.getClientRects().length && !node.closest('[hidden], [aria-hidden="true"]') &&
        getComputedStyle(node).visibility === 'visible';
    const urlOf = element => {
        const raw = element.getAttribute('href') || element.getAttribute('data-href') || element.getAttribute('data-url');
        if (!raw) return null;
        try {
            const url = new URL(raw, here);
            // Some official course cards still emit an HTTP link. Navigate over HTTPS on the same verified host.
            if (url.protocol === 'http:' && !url.port) url.protocol = 'https:';
            return isStudy(url) ? url : null;
        } catch (_) {
            return null;
        }
    };
    const interactive = 'a, button, [role="tab"], [role="button"]';
    const coursePage = /\/(?:mycourse\/(?:stu|studentstudy)|visit\/stucoursemiddle)(?:[./]|$)/i;
    const campusCourseCard = url => url.hostname === 'mooc.ucas.edu.cn' && /^\/courselist\/opencoursenewfy\/?$/i.test(url.pathname);
    const workList = /\/(?:work|homework)\//i;
    const hasCourseId = url => [...url.searchParams.keys()].some(key => /^courseid$/i.test(key));
    const campusCatalog = here.hostname === 'mooc.ucas.edu.cn' && /^\/courselist\/mycourse\/?$/i.test(here.pathname);
    const courseIdentifier = /^[a-z0-9_-]{1,100}$/i;
    const courseScope = url => {
        const candidates = pattern => new Set([...url.searchParams].filter(([name]) => pattern.test(name)).map(([, value]) => value));
        const courses = candidates(/^courseid$/i);
        const classes = candidates(/^(clazzid|classid)$/i);
        if (courses.size !== 1 || classes.size > 1 || ![...courses, ...classes].every(value => courseIdentifier.test(value))) return '';
        return [[...courses][0], ...classes].join('/');
    };
    const semesterPattern = /^(20\d{2})\s*[-–—]\s*20\d{2}\s*([秋春夏冬])季学期$/;
    const semesterOrder = element => {
        const match = semesterPattern.exec(clean(element.textContent));
        return Number(match[1]) * 10 + '秋冬春夏'.indexOf(match[2]);
    };

    if (action === 'work') {
        if (!coursePage.test(here.pathname)) return null;
        if (!hasCourseId(here) && !(here.hostname === 'mooc.mooc.ucas.edu.cn' && /\/mycourse\/stu\/?$/i.test(here.pathname))) return null;
        const tabs = [...document.querySelectorAll(interactive)].filter(element =>
            visible(element) && clean(element.innerText) === '作业');
        const tab = tabs.find(element => element.closest('nav, aside, [role="navigation"], [role="tablist"]')) ||
            (tabs.length === 1 ? tabs[0] : null);
        if (!tab) return null;
        const url = urlOf(tab);
        if (url && workList.test(url.pathname)) return {state: 'work', next: url.href};
        const href = tab.getAttribute('href');
        if (!href || href.startsWith('#') || /^javascript:/i.test(href)) {
            tab.click();
            return {state: 'work'};
        }
        return null;
    }

    if (here.hostname === 'mooc.ucas.edu.cn' && /^\/portal\/?$/.test(here.pathname)) {
        const links = [...document.querySelectorAll('a[href]')];
        // The authenticated portal exposes these entries in a dropdown, which may be collapsed.
        const space = links.find(element => clean(element.textContent) === '个人空间');
        const signedIn = links.some(element => clean(element.textContent) === '退出登录');
        if (action === 'session') {
            const signIn = links.some(element => /^(登录|请登录|立即登录|校园登录|校内登录)$/.test(clean(element.textContent)));
            return !document.querySelector('input[type="password"]') && (signedIn || space && !signIn)
                ? {state: 'authenticated'} : null;
        }
        return space || signedIn ? {state: 'portal'} : null;
    }

    if (action === 'session' && (!campusCatalog || document.querySelector('input[type="password"]'))) return null;

    const roots = [...document.querySelectorAll('#courselist, #courseData')].filter(visible);
    const listRoute = /\/courselist\/(?:mycourse|courselist)(?:[./]|$)/i.test(here.pathname);
    const courseTab = [...document.querySelectorAll('a, button, span, [role="tab"]')].some(element =>
        element.childElementCount === 0 && clean(element.textContent) === '我学的课' && visible(element));
    if (!roots.length && !listRoute && !courseTab) return null;

    let term = '';
    let currentTerm = false;
    let allTerms = false;
    if (campusCatalog) {
        const bodyText = clean(document.body.innerText);
        allTerms = /当前展示的是\s*全部课程/.test(bodyText);
        const displayed = /当前展示的是\s*(20\d{2}\s*[-–—]\s*20\d{2}\s*[秋春夏冬]季学期)\s*的课程/.exec(bodyText);
        term = displayed ? displayed[1] : '';
        if (term) {
            const dropdown = document.querySelectorAll('#selectddxs .zse_ul a, select option');
            const available = [...dropdown].filter(option => !option.disabled && semesterPattern.test(clean(option.textContent)));
            available.sort((left, right) => semesterOrder(right) - semesterOrder(left));
            currentTerm = available.length > 0 && semesterOrder(available[0]) === semesterOrder({textContent: term});
        }
        if (action === 'review-all' && !allTerms) {
            const all = element => /^(全部|全部课程)$/.test(clean(element.textContent));
            const menu = document.querySelector('#selectddxs');
            const trigger = menu && menu.querySelector('.zse_p');
            const allOption = menu && Array.from(menu.querySelectorAll('.zse_ul a')).find(all);
            if (trigger && allOption && visible(trigger)) {
                if (visible(allOption)) allOption.click();
                else if (!all(trigger)) trigger.click();
                return {state: 'term-wait'};
            }
            const select = [...document.querySelectorAll('select')].find(element => visible(element) &&
                [...element.options].some(option => semesterPattern.test(clean(option.textContent))));
            const option = select && [...select.options].find(item => !item.disabled && all(item));
            if (option && select.value !== option.value) {
                select.value = option.value;
                select.dispatchEvent(new Event('input', {bubbles: true}));
                select.dispatchEvent(new Event('change', {bubbles: true}));
            }
            return {state: 'term-wait'};
        }
        if (action === 'list' && !term && allTerms) {
            const campusSelect = document.querySelector('#selectddxs');
            const campusTrigger = campusSelect && campusSelect.querySelector('.zse_p');
            if (campusTrigger && visible(campusTrigger)) {
                const terms = [...campusSelect.querySelectorAll('.zse_ul a')].filter(element =>
                    semesterPattern.test(clean(element.textContent)));
                terms.sort((left, right) => semesterOrder(right) - semesterOrder(left));
                const latest = terms[0];
                if (latest && visible(latest)) latest.click();
                else if (latest && clean(campusTrigger.textContent) === '全部') campusTrigger.click();
                return {state: 'term-wait'};
            }

            const nativeSelect = [...document.querySelectorAll('select')].find(element => visible(element) &&
                [...element.options].some(option => semesterPattern.test(clean(option.textContent))));
            if (nativeSelect) {
                const terms = [...nativeSelect.options].filter(option => !option.disabled && semesterPattern.test(clean(option.textContent)));
                terms.sort((left, right) => semesterOrder(right) - semesterOrder(left));
                if (!terms.length || nativeSelect.value === terms[0].value) return {state: 'term-wait'};
                nativeSelect.value = terms[0].value;
                nativeSelect.dispatchEvent(new Event('input', {bubbles: true}));
                nativeSelect.dispatchEvent(new Event('change', {bubbles: true}));
                return {state: 'term-wait'};
            }

            const nodes = [...document.querySelectorAll('li, a, button, span, div, [role="option"]')];
            const terms = nodes.filter(element => visible(element) && semesterPattern.test(clean(element.textContent)));
            if (terms.length) {
                terms.sort((left, right) => semesterOrder(right) - semesterOrder(left));
                terms[0].click();
                return {state: 'term-wait'};
            }

            const controls = [...document.querySelectorAll('input[readonly], [role="combobox"], a, button, label, span, div, p')];
            const all = controls.find(element => visible(element) && clean(element.value || element.textContent) === '全部');
            if (all) all.click();
            return {state: 'term-wait'};
        }
    }
    if (action === 'review-all' && !allTerms) return null;

    const courseLinks = new Map();
    const containers = roots.length ? roots : [document.body];
    let candidateCards = 0;
    for (const root of containers) {
        candidateCards = Math.max(candidateCards, [...root.querySelectorAll('li dt, .course-card, .courseCard')].filter(visible).length);
        for (const link of root.querySelectorAll('a[href], [data-href], [data-url]')) {
            const url = urlOf(link);
            if (!url || !(coursePage.test(url.pathname) || campusCourseCard(url)) || !hasCourseId(url) || !visible(link)) continue;
            url.hash = '';
            const card = link.closest('li, .course-card, .courseCard');
            const label = card && card.querySelector('dt');
            const image = link.querySelector('img[alt]');
            const title = clean(link.getAttribute('title') || label && label.innerText || link.innerText || image && image.alt).slice(0, 120);
            const ids = [];
            for (const name of ['courseId', 'clazzId', 'classId']) {
                const pair = [...url.searchParams].find(([key]) => key.toLowerCase() === name.toLowerCase());
                if (pair && courseIdentifier.test(pair[1])) ids.push(name + '=' + pair[1]);
            }
            if (!ids.some(id => id.startsWith('courseId='))) continue;
            const key = url.hostname + '|' + ids.join('&');
            const previous = courseLinks.get(key);
            courseLinks.set(key, {url: url.href, title: title || (previous ? previous.title : ''), key, scope: courseScope(url)});
        }
    }
    const courses = [...courseLinks.values()];
    const nodes = [...document.querySelectorAll('body *')].filter(node => node.childElementCount === 0 && visible(node));
    const empty = !courses.length && nodes.some(node => /^(暂无课程|暂无数据|没有课程)[。！~～! ]*$/.test(clean(node.textContent)));
    if (action === 'session') return courses.length || empty ? {state: 'authenticated'} : null;
    const more = nodes.some(node => /^(下一页|下页|加载更多|查看更多课程)$/.test(clean(node.textContent)) &&
        !node.closest('[disabled], [aria-disabled="true"], .disabled'));
    const nextButton = [...document.querySelectorAll('a[href]')].find(element =>
        visible(element) && !element.closest('[aria-disabled="true"], .disabled') &&
        /^(下一页|下页)$/.test(clean(element.innerText)));
    const next = nextButton && urlOf(nextButton);
    const nextPage = next && next.hostname === here.hostname && next.pathname === here.pathname && next.href !== here.href
        ? next.href : '';
    return {state: 'list', term, currentTerm, allTerms, empty, courses: courses.slice(0, 100), next: nextPage,
        partial: courses.length > 100 || candidateCards > courses.length || more && !nextPage};
})('__EASYDDL_ACTION__')
