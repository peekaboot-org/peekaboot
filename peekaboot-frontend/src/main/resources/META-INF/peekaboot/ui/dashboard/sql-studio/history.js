/** The last statements of this browser tab, newest first. They end with the browser tab. */
const STORAGE_KEY = 'peekaboot-sql-studio-history';
const LIMIT = 20;

/** `storage` returns the store and may throw, as reading `window.sessionStorage` does where storage is blocked. */
export function createHistory(storage = () => window.sessionStorage) {
    let statements = stored();

    function stored() {
        try {
            const read = JSON.parse(storage().getItem(STORAGE_KEY));
            return Array.isArray(read) ? read.filter(sql => typeof sql === 'string').slice(0, LIMIT) : [];
        } catch {
            return [];
        }
    }

    function add(sql) {
        statements = [sql, ...statements.filter(other => other !== sql)].slice(0, LIMIT);
        try {
            storage().setItem(STORAGE_KEY, JSON.stringify(statements));
        } catch {
            /* the list then lasts until the page is reloaded */
        }
    }

    return {add, entries: () => [...statements]};
}
