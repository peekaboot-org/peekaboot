/**
 * A captured query as a statement for the SQL Studio editor, with the values it ran with in place
 * of its placeholders.
 *
 * A filled value must never change what the statement means. So the reading here takes only what
 * every supported database reads the same way, and where that ends nothing is filled. A value that
 * is not certain to be whole and safe leaves its `?`, for the reader to fill in.
 */
import {formatCount} from '../../shared/format.js';
import {findSpan} from '../../shared/trace-spans.js';

const SPACE = /\s+/y;
const LINE_COMMENT = /--(?=[ \t\r\n]|$)[^\r\n]*(?=\r?\n|$)/y;
/** Not nested, which PostgreSQL alone reads as one comment, and not MySQL's kind that it executes. */
const BLOCK_COMMENT = /\/\*(?!M?!)(?:(?!\/\*)[^])*?\*\//y;
/** A backslash escapes on some databases and is a plain character on others, so a text with one ends the reading. */
const QUOTED = /'[^'\\]*(?:''[^'\\]*)*'(?!')|"[^"\\]*(?:""[^"\\]*)*"(?!")/y;
/** A name on one database is a subscript or an operator on another, so only what is harmless in all of them. */
const BRACKETED = /`(?:[\p{L}\p{N}_ $.]|-(?!-))*`|\[[\p{L}\p{N}_ .,:]*\]/uy;
const ESCAPED_OPERATOR = /\?\?(?!\?)/y;
const PLACEHOLDER = /\?(?![\p{L}\p{N}_?'"`$@#.\\])/uy;
const WORD = /[\p{L}_][\p{L}\p{N}_$]*|\p{N}[\p{L}\p{N}_]*/uy;
const SYMBOL = /[-+*/%=<>!~|&^:;,.()@]/y;

const ORACLE_QUOTE = /n?q'/iy;
/**
 * The escape character that Spring Data writes behind each LIKE, as each database spells a single backslash. The
 * backend's SqlLiteralMasker keeps it by the same rule.
 */
const PLAIN_BACKSLASH = /[ \t\n\v\f\r]+'\\'(?!')/y;
const DOUBLED_BACKSLASH = /[ \t\n\v\f\r]+'\\\\'(?!')/y;
const BACKSLASHES = {
    POSTGRESQL: PLAIN_BACKSLASH, H2: PLAIN_BACKSLASH, HSQLDB: PLAIN_BACKSLASH, SQLITE: PLAIN_BACKSLASH,
    ORACLE: PLAIN_BACKSLASH, SQLSERVER: PLAIN_BACKSLASH, DERBY: PLAIN_BACKSLASH,
    MYSQL: DOUBLED_BACKSLASH, MARIADB: DOUBLED_BACKSLASH
};
const BEFORE_A_NAME = /^[.:@]$/;
const JOINS_A_PLACEHOLDER = /[\p{L}\p{N}_?'"`$@#.\\]$/u;

/** Both are read off a word and the one before it. Behind a dot the word is a column. */
const STARTS_A_LIST = /^(?:order|siblings|group) by$/i;
const ENDS_A_LIST = /^(?!\. ).* (?:select|having|limit|offset|fetch|for|union|intersect|except|window)$/i;

const TEXT = /^'[^'\\\r]*(?:''[^'\\\r]*)*'$/;
const ASCII = /^\p{ASCII}*$/u;
const NUMBER = /^-?\d+(?:\.\d+)?(?:E-?\d+)?$/;
const WORD_VALUE = /^(?:NULL|true|false)$/;
const BINARY = /^X'(?:[0-9A-F]{2})*'$/;
const TIME_WITH_ZONE = /^'(?:[-+]?\d{4,}-\d\d-\d\dT)?\d\d:\d\d(?::\d\d(?:\.\d+)?)?(?:Z|[-+]\d\d:\d\d(?::\d\d)?)(?:\[[^\]]*\])?'$/;
const UTC_TIMESTAMP = /^'\d{4}-\d\d-\d\dT[\d:.]+Z'$/;

/** Behind a time that was bound in another zone than the JVM's: the literal is that zone's clock. */
const OFFSET_NOTE = / \/\* UTC[-+]\d\d:\d\d(?::\d\d)? \*\/$/;
/** Where the driver sends such a time as that clock alone. PostgreSQL's sends the instant, which a column with a zone compares. */
const CLOCK_PRODUCTS = ['H2', 'MYSQL', 'MARIADB'];

/** Whose drivers send a time as the clock of the JVM, which the trace has. Of any other the server says so per data source. */
const JVM_CLOCK_PRODUCTS = ['POSTGRESQL', 'H2', 'HSQLDB', 'SQLITE', 'ORACLE', 'SQLSERVER', 'DERBY'];
const CLOCK_TIME = /^'(?:[-+]?\d{4,}-\d\d-\d\dT)?\d\d:\d\d(?::\d\d(?:\.\d+)?)?'$/;

/** Where X'00' is binary. PostgreSQL reads bits, and others refuse it. */
const BINARY_PRODUCTS = ['H2', 'MYSQL', 'MARIADB'];

/**
 * The query of the span `spanId`, or null where the trace has none. `sql` has every value filled in
 * that is certain, `remaining` counts the placeholders left and is null where they cannot be told
 * apart, and `incomplete` says that the SQL itself lacks a part. `poolName` is the name the trace
 * has for the data source, `dataSource` the bean the server matched to the span, or null.
 * `earlierRun` says that the trace is of an earlier run, so `dataSource` is from `matchedNow`.
 *
 * `sources` are the tab's data sources, which tell whether a time is certain. `matchedNow` is the
 * server's match among this run's data sources, for a span that names none.
 */
export function statementFromTrace(trace, spanId, {maskLiteral = '******', sources, matchedNow} = {}) {
    const query = trace.data.queries?.find(candidate => candidate.spanId === spanId);
    if (!query?.statement) return null;
    const {text, parameters, omittedParameterSets, incomplete} = query.statement;
    const named = findSpan(trace, spanId)?.call?.dataSource?.value ?? null;
    // a call target names the data source only for a trace of the run in progress
    const earlierRun = named === null && Boolean(matchedNow?.earlierRun);
    const dataSource = earlierRun ? matchedNow.dataSource : named;
    const captured = {sql: text, poolName: query.dataSourceName, dataSource, earlierRun, remaining: 0, incomplete};

    const placeholders = findPlaceholders(text, query.dbSystem);
    if (!placeholders) return {...captured, remaining: text.includes('?') ? null : 0};
    // a mask or a missing part can have swallowed placeholders, and the count could still fit
    const fits = !incomplete && !text.includes(maskLiteral) && !omittedParameterSets
        && parameters.length === 1 && parameters[0].length === placeholders.length;
    if (!fits) return {...captured, remaining: placeholders.length};

    // keepsJvmClock describes this run's driver, which need not be the one an earlier run sent the time with
    const convertsTimes = !JVM_CLOCK_PRODUCTS.includes(query.dbSystem)
        && (earlierRun || !keepsJvmClock(sources, dataSource));
    let end = 0;
    let sql = '';
    placeholders.forEach(({index, inList}, position) => {
        const bound = parameters[0][position];
        const uncertain = inList || (convertsTimes && CLOCK_TIME.test(bound));
        const value = uncertain ? null : safeLiteral(bound, query.dbSystem, maskLiteral);
        if (value === null) captured.remaining++;
        sql += text.slice(end, index) + (value ?? '?');
        end = index + 1;
    });
    return {...captured, sql: sql + text.slice(end)};
}

/**
 * `statementFromTrace`, and where the span names no data source, as on every trace of an earlier run,
 * with the server's match among this run's: `matchNow()` answers it, or null.
 */
export async function capturedStatement(trace, spanId, {matchNow, ...options}) {
    const captured = statementFromTrace(trace, spanId, options);
    if (captured?.dataSource !== null) return captured;
    return statementFromTrace(trace, spanId, {...options, matchedNow: await matchNow()});
}

/** Whether the driver behind the data source bean `dataSource` is known to send the clock of the JVM. */
function keepsJvmClock(sources, dataSource) {
    return Boolean(sources?.find(({name}) => name === dataSource)?.keepsJvmClock);
}

/**
 * The placeholders of `sql` in order, or null where it is not certain which `?` is one. `inList`
 * marks one in an ORDER BY, GROUP BY or DISTINCT ON, where a number can name a column.
 */
function findPlaceholders(sql, dbSystem) {
    const placeholders = [];
    // whether the reading is in such a list, for each parenthesis that is open
    const inList = [false];
    let position = 0;
    let previous = {};
    let phrase = '';

    const take = pattern => {
        pattern.lastIndex = position;
        const found = pattern.exec(sql)?.[0];
        if (found) position += found.length;
        return found;
    };

    while (position < sql.length) {
        if (take(SPACE) || take(LINE_COMMENT) || take(BLOCK_COMMENT)) continue;
        const start = position;
        if (sql.startsWith('--', start) || sql.startsWith('/*', start) || sql.startsWith('//', start) || take(ORACLE_QUOTE)) return null;

        let token;
        if (take(QUOTED)) {
            token = {quoted: true};
        } else if (take(BRACKETED)) {
            token = {};
        } else if (take(ESCAPED_OPERATOR)) {
            token = {};
        } else if (take(PLACEHOLDER)) {
            if (JOINS_A_PLACEHOLDER.test(sql.slice(Math.max(0, start - 2), start))) return null;
            placeholders.push({index: start, inList: inList.at(-1)});
            token = {placeholder: true};
        } else {
            const text = take(WORD) ?? take(SYMBOL);
            if (!text) return null;
            if (text === '(') inList.push(inList.at(-1) || /^distinct on$/i.test(phrase));
            if (text === ')' && inList.length > 1) inList.pop();
            phrase = `${phrase.split(' ').at(-1)} ${text}`;
            if (STARTS_A_LIST.test(phrase)) inList[inList.length - 1] = true;
            if (ENDS_A_LIST.test(phrase)) inList[inList.length - 1] = false;
            token = {text};
            const escapes = /^escape$/i.test(text) && !BEFORE_A_NAME.test(previous.text) && BACKSLASHES[dbSystem];
            if (escapes && take(escapes)) {
                previous = token;
                token = {quoted: true};
            }
        }
        // two texts side by side are one text
        if ((token.quoted && previous.placeholder) || (token.placeholder && (previous.quoted || previous.placeholder))) return null;
        previous = token;
    }
    return placeholders;
}

/** The value as SQL that can stand anywhere its placeholder stood, or null. */
function safeLiteral(value, dbSystem, maskLiteral) {
    if (value.includes(maskLiteral)) return null;
    if (OFFSET_NOTE.test(value)) {
        return CLOCK_PRODUCTS.includes(dbSystem) ? safeLiteral(value.replace(OFFSET_NOTE, ''), dbSystem, maskLiteral) : null;
    }
    if (WORD_VALUE.test(value)) return value;
    // a sign would join the one before it into a comment, and a cast behind it would bind first
    if (NUMBER.test(value)) return value.startsWith('-') ? `(${value})` : value;
    if (BINARY.test(value)) return BINARY_PRODUCTS.includes(dbSystem) ? value : null;
    // without the N that marks a national text, SQL Server replaces what its code page lacks
    if (dbSystem === 'SQLSERVER' && !ASCII.test(value)) return null;
    // PostgreSQL drops the zone before it compares with a timestamp column, and MySQL drops the Z
    if (TIME_WITH_ZONE.test(value) && !(dbSystem === 'H2' && UTC_TIMESTAMP.test(value))) return null;
    return TEXT.test(value) ? value : null;
}

function isUnnamed({poolName}) {
    return poolName == null || /^HikariPool-\d+$/.test(poolName);
}

/** What the reader has to know about a captured statement now in the editor. `sources` is null while they are unknown. */
export function openingNote({sql, poolName, dataSource, earlierRun, remaining, incomplete}, {sources, maskLiteral, locale}) {
    return [
        'Opened from a trace. Nothing has run.',
        incomplete ? 'The recorded statement is incomplete, so complete it before you run it.' : leftToFillIn(remaining, locale),
        sql.includes(maskLiteral) && `A part of it is masked as ${maskLiteral}.`,
        earlierRun && dataSource !== null && 'The trace is from an earlier run. Peekaboot matched the query to this run’s data sources.',
        whereItRan(sources, poolName, dataSource)
    ].filter(Boolean).join(' ');
}

function whereItRan(sources, poolName, dataSource) {
    if (dataSource != null) {
        const unnamed = sources && sources.filter(isUnnamed);
        const canBeAnother = unnamed && unnamed.length > 1 && unnamed.some(({name}) => name === dataSource);
        return canBeAnother
            ? `The query ran on “${poolName}”, which can also be the database of another data source. Check the selected one before you run it.`
            : null;
    }
    if (poolName == null) return 'The trace does not name the data source the query ran on. Check the selected one before you run it.';
    return sources
        ? `The query ran on “${poolName}”, which matches no single data source here. Check the selected one before you run it.`
        : `The query ran on “${poolName}”. Check the selected data source before you run it.`;
}

function leftToFillIn(remaining, locale) {
    if (remaining === null) return 'Peekaboot cannot tell which ? stand for a value. Fill those in.';
    if (remaining === 0) return null;
    return `${formatCount(remaining, 'value', {locale})} ${remaining === 1 ? 'is' : 'are'} left to fill in, ${remaining === 1 ? '' : 'each '}shown as ?.`;
}
