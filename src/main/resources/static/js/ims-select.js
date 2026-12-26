// A long list of choices is searched in the box it is shown in: the field a person sees is a text box over the
// options, and the select under it stays the form's - its name, its value and its validation. A select with
// data-source takes its options from the server instead ([{id, label}] for ?q=), for lists too long to write in a page.
(() => {
    const LONG = 8;
    const SHOWN = 50;
    const words = document.currentScript?.dataset ?? {};
    let made = 0;

    const fold = value => value.normalize('NFKC').toLowerCase()
        .replace(/[يى]/g, 'ی').replace(/ك/g, 'ک')
        .replace(/[٠-٩]/g, digit => '٠١٢٣٤٥٦٧٨٩'.indexOf(digit))
        .replace(/[۰-۹]/g, digit => '۰۱۲۳۴۵۶۷۸۹'.indexOf(digit))
        .replace(/[\s\u200c]/g, '');

    function enhance(select) {
        const source = select.dataset.source;
        if (select.dataset.searchable || select.disabled || select.multiple
            || (!source && select.options.length <= LONG)) return;
        select.dataset.searchable = 'true';

        const id = 'ims-choice-' + (++made);
        const box = document.createElement('div');
        box.className = 'ims-choice';
        const input = document.createElement('input');
        input.type = 'text';
        input.className = select.className || 'form-control';
        input.autocomplete = 'off';
        input.setAttribute('role', 'combobox');
        input.setAttribute('aria-autocomplete', 'list');
        input.setAttribute('aria-expanded', 'false');
        input.setAttribute('aria-controls', id);
        const name = select.getAttribute('aria-label');
        if (name) input.setAttribute('aria-label', name);
        const list = document.createElement('ul');
        list.id = id;
        list.className = 'ims-choice-list';
        list.setAttribute('role', 'listbox');
        list.hidden = true;
        select.before(box);
        box.append(input, list, select);
        select.classList.add('ims-choice-value');
        select.tabIndex = -1;
        select.setAttribute('aria-hidden', 'true');

        const none = Array.from(select.options).find(option => option.value === '');
        let shown = [];
        let at = -1;
        let asked = 0;
        let timer;

        const chosen = () => select.selectedOptions[0];
        const show = () => {
            const option = chosen();
            input.value = option && option.value !== '' ? option.text : '';
            input.placeholder = none ? none.text : words.placeholder || '';
        };
        const close = () => {
            list.hidden = true;
            at = -1;
            input.setAttribute('aria-expanded', 'false');
            input.removeAttribute('aria-activedescendant');
        };
        const mark = index => {
            at = index;
            Array.from(list.children).forEach((row, i) => row.setAttribute('aria-selected', String(i === at)));
            const row = list.children[at];
            if (row?.id) {
                input.setAttribute('aria-activedescendant', row.id);
                row.scrollIntoView({ block: 'nearest' });
            }
        };
        const draw = choices => {
            shown = choices.slice(0, SHOWN);
            list.replaceChildren(...shown.map((choice, i) => {
                const row = document.createElement('li');
                row.id = id + '-' + i;
                row.setAttribute('role', 'option');
                row.textContent = choice.label;
                row.addEventListener('mousedown', event => {
                    event.preventDefault();
                    pick(choice);
                });
                return row;
            }));
            if (!shown.length) {
                const row = document.createElement('li');
                row.className = 'ims-choice-none';
                row.textContent = words.none || '';
                list.append(row);
            }
            list.hidden = false;
            input.setAttribute('aria-expanded', 'true');
            mark(shown.length ? 0 : -1);
        };
        const pick = choice => {
            const value = String(choice.value);
            if (!Array.from(select.options).some(option => option.value === value)) {
                select.add(new Option(choice.label, value));
            }
            select.value = value;
            select.dispatchEvent(new Event('input', { bubbles: true }));
            select.dispatchEvent(new Event('change', { bubbles: true }));
            show();
            close();
        };
        const find = term => {
            if (!source) {
                const wanted = fold(term);
                draw(Array.from(select.options).filter(option => !option.disabled && fold(option.text).includes(wanted))
                    .map(option => ({ value: option.value, label: option.text })));
                return;
            }
            const turn = ++asked;
            fetch(source + (source.includes('?') ? '&' : '?') + 'q=' + encodeURIComponent(term), { headers: { Accept: 'application/json' } })
                .then(response => response.ok ? response.json() : [])
                .catch(() => [])
                .then(found => {
                    // An answer to what was typed before, or one that comes after the field was left, is not shown.
                    if (turn !== asked || document.activeElement !== input) return;
                    const choices = found.map(item => ({ value: item.id, label: item.label }));
                    draw(none && !term ? [{ value: '', label: none.text }, ...choices] : choices);
                });
        };

        input.addEventListener('focus', () => {
            input.select();
            find('');
        });
        input.addEventListener('input', () => {
            clearTimeout(timer);
            timer = setTimeout(() => find(input.value), source ? 200 : 0);
        });
        input.addEventListener('keydown', event => {
            if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
                event.preventDefault();
                if (list.hidden) find('');
                else if (shown.length) mark((at + (event.key === 'ArrowDown' ? 1 : -1) + shown.length) % shown.length);
            } else if (event.key === 'Enter' && !list.hidden) {
                event.preventDefault();
                if (shown[at]) pick(shown[at]);
            } else if (event.key === 'Escape' && !list.hidden) {
                event.stopPropagation();
                show();
                close();
            }
        });
        input.addEventListener('blur', () => {
            clearTimeout(timer);
            asked++;
            // Emptied by hand is "none", where there is one; anything else half typed is what was chosen.
            if (!input.value && none && select.value !== '') pick({ value: '', label: none.text });
            show();
            close();
        });
        // The browser puts its own message on the select; the box is where the person is.
        select.addEventListener('focus', () => input.focus());
        select.addEventListener('change', show);
        select.form?.addEventListener('reset', () => setTimeout(show));
        show();
    }

    const root = document.querySelector('main') || document.body;
    root.querySelectorAll('select').forEach(enhance);
    new MutationObserver(records => {
        for (const record of records) {
            for (const node of record.addedNodes) {
                if (node.nodeType !== Node.ELEMENT_NODE) continue;
                if (node.matches('select')) enhance(node);
                node.querySelectorAll('select').forEach(enhance);
            }
        }
    }).observe(root, { childList: true, subtree: true });
})();

// A small form beside a record's buttons (.ims-ask) is done with when the person goes elsewhere.
document.addEventListener('click', event => {
    for (const open of document.querySelectorAll('.ims-ask[open]')) {
        if (event.target.isConnected && !open.contains(event.target)) open.open = false;
    }
});
document.addEventListener('keydown', event => {
    const open = event.key === 'Escape' && document.querySelector('.ims-ask[open]');
    if (open) {
        open.open = false;
        open.querySelector('summary').focus();
    }
});
