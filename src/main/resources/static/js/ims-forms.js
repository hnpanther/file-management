// The IMS form designer and the rows of a repeating group: both keep the JSON the server reads in a hidden field,
// so that nobody has to write it.
(() => {
    let made = 0;
    const row = values => ({ uid: ++made, ...values });

    // The fields of a form template, from and to its schema ({fields: [{key, label, type, required, options, columns}]}).
    window.imsFormDesigner = schema => ({
        fields: [],
        init() {
            let read = {};
            try {
                read = JSON.parse(schema || '{}');
            } catch { /* what cannot be read is started afresh */ }
            const list = Array.isArray(read) ? read : read.fields || [];
            this.fields = list.map(field => this.opened(field));
            if (!this.fields.length) this.add();
        },
        opened(field = {}) {
            return row({
                key: field.key || '', label: field.label || '', type: field.type || 'text', required: !!field.required,
                options: (field.options || []).join('\n'), columns: (field.columns || []).map(column => this.opened(column))
            });
        },
        add() {
            this.fields.push(this.opened({ key: this.free('field', this.fields) }));
        },
        addColumn(field) {
            field.columns.push(this.opened({ key: this.free('col', field.columns) }));
        },
        free(prefix, among) {
            let n = among.length + 1;
            while (among.some(field => field.key === prefix + n)) n++;
            return prefix + n;
        },
        move(index, by) {
            const [field] = this.fields.splice(index, 1);
            this.fields.splice(index + by, 0, field);
        },
        written(field) {
            const out = { key: field.key.trim(), label: field.label.trim(), type: field.type, required: field.required };
            const options = field.options.split('\n').map(option => option.trim()).filter(Boolean);
            if (field.type === 'select') out.options = options;
            if (field.type === 'repeating_group') out.columns = field.columns.map(column => this.written(column));
            return out;
        },
        get json() {
            return JSON.stringify({ fields: this.fields.map(field => this.written(field)) });
        }
    });

    // The rows a person fills in for a repeating group: one object of the group's columns each.
    window.imsGroupRows = keys => ({
        rows: [],
        init() {
            this.add();
        },
        add() {
            this.rows.push(row(Object.fromEntries(keys.map(key => ['v_' + key, '']))));
        },
        remove(index) {
            this.rows.splice(index, 1);
        },
        get json() {
            return JSON.stringify(this.rows.map(r => Object.fromEntries(keys.map(key => [key, String(r['v_' + key])]))));
        }
    });
})();
document.addEventListener('alpine:init', () => {
    Alpine.data('imsFormDesigner', imsFormDesigner);
    Alpine.data('imsGroupRows', imsGroupRows);
});
