import assert from 'node:assert/strict';
import test from 'node:test';

import {
    capturedStatement, openingNote, statementFromTrace
} from '../../main/resources/META-INF/peekaboot/ui/dashboard/sql-studio/statement-from-trace.js';

const MASK = '******';

/** The span of the query as the server serves it: `call.dataSource` is the bean it matched, or null. */
function databaseSpan(spanId, matched) {
    const dataSource = matched ? {value: matched, origin: 'CONFIGURATION'} : null;
    return {spanId, children: [], callType: 'DATABASE', call: matched === undefined ? null : {dataSource}};
}

function traceOf(text, parameters = [], {dbSystem = 'H2', omittedParameterSets = 0, incomplete = false, matched = undefined, orphaned = false} = {}) {
    const statement = {text, formatted: null, parameters, omittedParameterSets, incomplete};
    const spans = {children: [{spanId: 'mid', children: [databaseSpan('q1', matched)]}], spanId: 'root'};
    return {data: {
        rootSpan: orphaned ? null : spans,
        orphans: orphaned ? [spans] : [],
        queries: [{spanId: 'other', statement: {text: 'select 0', parameters: []}},
            {spanId: 'q1', dbSystem, dataSourceName: 'orders-db', statement}]
    }};
}

/** What the editor gets for a statement that ran once with these values. */
const filled = (text, values, options) => {
    const {sql, remaining} = statementFromTrace(traceOf(text, [values], options), 'q1');
    return [sql, remaining];
};

test('every complete value takes its placeholder, in order', () => {
    assert.deepEqual(
        statementFromTrace(traceOf('select * from t where a = ? and b in (?, ?)', [['1', "'x'", 'NULL']]), 'q1'),
        {sql: "select * from t where a = 1 and b in ('x', NULL)", poolName: 'orders-db', dataSource: null, earlierRun: false,
            remaining: 0, incomplete: false});
});

test('a statement without placeholders stays as it is', () => {
    assert.deepEqual(statementFromTrace(traceOf('select 1'), 'q1'),
        {sql: 'select 1', poolName: 'orders-db', dataSource: null, earlierRun: false, remaining: 0, incomplete: false});
});

test('a span the trace does not hold, or one without a statement, has none', () => {
    assert.equal(statementFromTrace(traceOf('select 1'), 'gone'), null);
    assert.equal(statementFromTrace({data: {queries: [{spanId: 'q1', statement: null}]}}, 'q1'), null);
    assert.equal(statementFromTrace({data: {}}, 'q1'), null);
});

test('numbers, texts and words keep their kind', () => {
    for (const value of ['0', '42', '12.50', '1.0E10', '1.5E-7', "''", "'42'", "'NULL'", 'NULL', 'true', 'false',
        "'2026-12-24T10:00'", "'it''s'", "'say \"hi\"'", "'50%'", "'a@b.example'", "'line\nbreak'", "'Zoë 🎄'"]) {
        assert.deepEqual(filled('select ?', [value]), [`select ${value}`, 0], value);
    }
});

test('a value that looks like SQL stays inside its quotes', () => {
    const value = "'x'' or 1 = 1; delete from t --'";
    assert.deepEqual(filled('select * from t where a = ? and b = ?', [value, '2']),
        [`select * from t where a = ${value} and b = 2`, 0]);
});

test('a value holding a question mark or a replacement pattern takes no other value', () => {
    assert.deepEqual(filled('select ?, ?', ["'what? $& $1'", '2']), ["select 'what? $& $1', 2", 0]);
});

// a - ? with -5 would otherwise read a - -5, and a -? the start of a comment
test('a negative number is wrapped, so nothing before or behind it joins its sign', () => {
    assert.deepEqual(filled('select 1 -?, ?::int', ['-5', '-2.5']), ['select 1 -(-5), (-2.5)::int', 0]);
});

test('a value that is not certain to be whole and safe leaves its placeholder', () => {
    for (const value of [
        `'${MASK}'`, MASK, `'https://${MASK}@example.com/x'`,
        "'aaa' /* 5 characters omitted */", "X'00FF' /* 1 byte omitted */", '/* 1 parameter omitted */',
        String.raw`'C:\temp'`, String.raw`'ends in \'`,
        "'ar0: ARRAY [1, 2]' /* not a literal */", "'java.io.ByteArrayInputStream@1b2c3d' /* not a literal */",
        // the editor would turn it into a line feed
        "'a\r\nb'",
        'NaN', 'Infinity', "'open", "'a'b'", "'a' or 'b'", '1 or 1 = 1', '1; drop table t', '1--', '', 'name', '0x1F'
    ]) {
        assert.deepEqual(filled('select ?, ?', [value, '2']), ['select ?, 2', 1], value);
    }
});

test('binary is filled only where X\'..\' is binary', () => {
    for (const dbSystem of ['H2', 'MYSQL', 'MARIADB']) {
        assert.deepEqual(filled('select ?', ["X'00FF'"], {dbSystem}), ["select X'00FF'", 0], dbSystem);
    }
    for (const dbSystem of ['POSTGRESQL', 'SQLSERVER', 'postgresql', null]) {
        assert.deepEqual(filled('select ?', ["X'00FF'"], {dbSystem}), ['select ?', 1], String(dbSystem));
    }
    assert.deepEqual(filled('select ?', ["X'00F'"]), ['select ?', 1]);
});

// SQL Server keeps a plain text in one code page and would search for 'Zo?'
test('a text beyond ASCII is left out on SQL Server', () => {
    assert.deepEqual(filled('select ?, ?', ["'Zoë 🎄'", "'Zoe'"], {dbSystem: 'SQLSERVER'}), ["select ?, 'Zoe'", 1]);
});

// PostgreSQL drops the zone against a timestamp column, MySQL the Z, and neither fails
test('a time with a zone is filled only where the database keeps the zone', () => {
    const instant = "'2026-12-24T09:00:00Z'";
    for (const dbSystem of ['POSTGRESQL', 'MYSQL', 'MARIADB', 'SQLSERVER', null]) {
        assert.deepEqual(filled('select ?', [instant], {dbSystem}), ['select ?', 1], String(dbSystem));
    }
    assert.deepEqual(filled('select ?', [instant]), [`select ${instant}`, 0]);
    for (const value of ["'2026-12-24T10:00+01:00'", "'2026-12-24T10:00:00.123-05:30'", "'10:15:30+01:00'", "'10:15Z'",
        "'2026-12-24T10:00+01:00[Europe/Berlin]'", "'2026-12-24T09:00Z[UTC]'", "'+12026-12-24T09:00:00Z'"]) {
        assert.deepEqual(filled('select ?', [value], {dbSystem: 'POSTGRESQL'}), ['select ?', 1], value);
        assert.deepEqual(filled('select ?', [value]), ['select ?', 1], `${value} on H2`);
    }
    for (const value of ["'2026-12-24T10:00:00.123'", "'2026-12-24'", "'10:15:30'", "'at 09:00Z'"]) {
        assert.deepEqual(filled('select ?', [value], {dbSystem: 'POSTGRESQL'}), [`select ${value}`, 0], value);
    }
});

const CLOCKS = ["'2026-12-24T10:00'", "'2026-12-24T10:00:00.123'", "'10:15:30'", "'10:15'"];
const ORDERS = {name: 'orders', poolName: 'orders-db'};

/** What the editor gets for `value` where the server says this of the driver behind the data source. */
function filledOver(keepsJvmClock, value, dbSystem = 'MYSQL') {
    const sources = [{...ORDERS, keepsJvmClock}];
    return statementFromTrace(traceOf('select ?, ?', [[value, '2']], {dbSystem, matched: 'orders'}), 'q1', {sources}).sql;
}

// Connector/J can send the clock of the connection's zone, the trace has the one of the JVM
test('a time is left out where the driver of MySQL may send the clock of another zone', () => {
    for (const value of CLOCKS) {
        assert.equal(filledOver(false, value), 'select ?, 2', value);
        assert.equal(filledOver(false, value, 'MARIADB'), 'select ?, 2');
        assert.equal(filledOver(false, value, 'mysql'), 'select ?, 2', 'a database Peekaboot cannot name');
    }
    assert.equal(filledOver(false, "'2026-12-24'"), "select '2026-12-24', 2");
    assert.equal(filledOver(false, "'at 10:15'"), "select 'at 10:15', 2");
    assert.equal(filledOver(false, "'10:15' /* UTC-05:30 */"), "select '10:15', 2", 'bound in a zone of its own');
    assert.equal(filledOver(false, CLOCKS[0], 'POSTGRESQL'), `select ${CLOCKS[0]}, 2`);
});

test('a time is filled where the driver of MySQL keeps the clock of the JVM', () => {
    for (const value of CLOCKS) assert.equal(filledOver(true, value), `select ${value}, 2`);
});

test('a time is left out where nobody knows how MySQL is connected', () => {
    for (const sources of [undefined, null, [], [ORDERS], [{...ORDERS, name: 'inventory', keepsJvmClock: true}]]) {
        const trace = traceOf('select ?', [[CLOCKS[0]]], {dbSystem: 'MYSQL', matched: 'orders'});
        assert.equal(statementFromTrace(trace, 'q1', {sources}).sql, 'select ?', JSON.stringify(sources));
    }
});

test('keepsJvmClockFollowsTheServersMatch', () => {
    const sources = [{...ORDERS, keepsJvmClock: true}, {name: 'inventory', poolName: 'inventory-db', keepsJvmClock: false}];
    const sqlFor = matched => statementFromTrace(traceOf('select ?', [[CLOCKS[0]]], {dbSystem: 'MYSQL', matched}), 'q1', {sources}).sql;

    assert.equal(sqlFor('orders'), `select ${CLOCKS[0]}`);
    assert.equal(sqlFor('inventory'), 'select ?');
    // on a trace of the run in progress the pool name alone does not decide, the call target's match does
    assert.equal(sqlFor(null), 'select ?');
    assert.equal(sqlFor(undefined), 'select ?');
});

/** The server's answer for a span whose trace names no data source: its match among this run's data sources. */
const matchedNow = (dataSource, earlierRun = true) => ({dataSource, earlierRun});

test('anEarlierRunsTraceTakesTheServersMatchAmongThisRunsDataSources', () => {
    const read = (now, matched = null) => {
        const {dataSource, earlierRun} = statementFromTrace(traceOf('select 1', [], {matched}), 'q1', {matchedNow: now});
        return {dataSource, earlierRun};
    };

    assert.deepEqual(read(matchedNow('orders')), {dataSource: 'orders', earlierRun: true});
    assert.deepEqual(read(matchedNow(null)), {dataSource: null, earlierRun: true}, 'none or several fit');
    assert.deepEqual(read(matchedNow('orders', false)), {dataSource: null, earlierRun: false},
        'on a trace of the run in progress the call target decides');
    assert.deepEqual(read(null), {dataSource: null, earlierRun: false}, 'no answer');
});

// the trace has the clock of the earlier run's JVM, and keepsJvmClock describes this run's driver
test('aTimeIsLeftOutOnAnEarlierRunsMatch', () => {
    const trace = traceOf('select ?', [[CLOCKS[0]]], {dbSystem: 'MYSQL', matched: null});
    const sources = [{...ORDERS, keepsJvmClock: true}];

    assert.equal(statementFromTrace(trace, 'q1', {sources, matchedNow: matchedNow('orders')}).sql, 'select ?');
    assert.equal(statementFromTrace(traceOf('select ?', [["'x'"]], {dbSystem: 'MYSQL', matched: null}), 'q1',
        {sources, matchedNow: matchedNow('orders')}).sql, "select 'x'", 'any other value');
});

test('capturedStatementAsksTheServerOnlyWhereTheSpanNamesNoDataSource', async () => {
    const asked = [];
    const answering = answer => async () => {
        asked.push(answer);
        return answer;
    };

    const named = await capturedStatement(traceOf('select 1', [], {matched: 'inventory'}), 'q1', {matchNow: answering(matchedNow('orders'))});
    assert.equal(named.dataSource, 'inventory');
    assert.deepEqual(asked, []);

    const restored = await capturedStatement(traceOf('select 1', [], {matched: null}), 'q1', {matchNow: answering(matchedNow('orders'))});
    assert.deepEqual([restored.dataSource, restored.earlierRun], ['orders', true]);
    assert.equal(asked.length, 1);

    const unanswered = await capturedStatement(traceOf('select 1'), 'q1', {matchNow: answering(null)});
    assert.deepEqual([unanswered.dataSource, unanswered.earlierRun], [null, false], 'a failed request answers null');

    assert.equal(await capturedStatement(traceOf('select 1'), 'gone', {matchNow: answering(matchedNow('orders'))}), null);
    assert.equal(asked.length, 2, 'nothing to match for a query the trace does not hold');
});

// PostgreSQL compares the instant with a timestamptz column and the clock with a timestamp column, so no literal fits both
test('a value bound in a zone of its own is filled only where the clock alone finds it', () => {
    for (const text of ["'2026-09-29T09:00'", "'2026-09-29'", "'09:00'"]) {
        const value = `${text} /* UTC-05:30 */`;
        for (const dbSystem of ['H2', 'MYSQL', 'MARIADB']) {
            assert.deepEqual(filled('select ?, ?', [value, '2'], {dbSystem}), [`select ${text}, 2`, 0], `${value} on ${dbSystem}`);
        }
        for (const dbSystem of ['POSTGRESQL', 'SQLSERVER', 'ORACLE', null]) {
            assert.deepEqual(filled('select ?, ?', [value, '2'], {dbSystem}), ['select ?, 2', 1], `${value} on ${dbSystem}`);
        }
    }
    for (const value of ["'x' /* UTC */", "'x' /* UTC+01:00 */ or 1 = 1", "'x' /* UTC+01:00 */ /* not a literal */"]) {
        assert.deepEqual(filled('select ?', [value]), ['select ?', 1], value);
    }
});

test('more or fewer values than placeholders fill nothing', () => {
    assert.deepEqual(filled('select ?, ?', ['1']), ['select ?, ?', 2]);
    assert.deepEqual(filled('select ?', ['1', '2']), ['select ?', 1]);
    assert.deepEqual(filled('select ?', []), ['select ?', 1]);
    assert.equal(statementFromTrace(traceOf('select ?'), 'q1').remaining, 1);
});

test('a batch fills nothing, whichever of its sets it kept', () => {
    assert.equal(statementFromTrace(traceOf('insert into t values (?)', [['1'], ['2']]), 'q1').sql, 'insert into t values (?)');
    assert.deepEqual(filled('insert into t values (?)', ['1'], {omittedParameterSets: 3}), ['insert into t values (?)', 1]);
});

test('an incomplete statement fills nothing: its last placeholder stands for the rest', () => {
    const captured = statementFromTrace(traceOf('delete from t where a = ? and ?', [['1', '2']], {incomplete: true}), 'q1');
    assert.equal(captured.sql, 'delete from t where a = ? and ?');
    assert.equal(captured.incomplete, true);
});

// a mask can have swallowed a placeholder, and the count can still fit
test('a masked text fills nothing', () => {
    assert.deepEqual(filled(`update t set a = '${MASK}' where b = ?`, ['1']), [`update t set a = '${MASK}' where b = ?`, 1]);
});

test('the application names its own mask', () => {
    const trace = traceOf('select ?, ?', [["'#hidden#'", '1']]);
    assert.equal(statementFromTrace(trace, 'q1', {maskLiteral: '#hidden#'}).sql, 'select ?, 1');
});

test('a question mark in a text, a name or a comment is no placeholder', () => {
    for (const [before, after] of [
        ["'why?'", ''], ["'it''s?'", ''], ['"a?b"', ''], ['"a""?"', ''], ["N'?'", ''],
        ['/* a? */ 1', ''], ['1 /*+ hint? */', ''], ['1 -- why?\n', ''], ['1 -- why?\r\n', ''], ['1', ' -- why?']
    ]) {
        const sql = value => `select ${before}, ${value}${after}`;
        assert.deepEqual(filled(sql('?'), ['5']), [sql('5'), 0], before + after);
    }
});

test('the doubled question mark of PostgreSQL\'s operators is no placeholder', () => {
    assert.deepEqual(filled('select a ?? ? , b ??| ?', ["'k'", '2']), ["select a ?? 'k' , b ??| 2", 0]);
});

// a bound number there is a constant, a written one names a column
test('a value to sort or group by leaves its placeholder', () => {
    for (const [sql, expected] of [
        ['select a from t where b = ? order by ?', 'select a from t where b = 7 order by ?'],
        ['select a from t where b = ? order by a, ? desc', 'select a from t where b = 7 order by a, ? desc'],
        ['select a from t where b = ? group by (?)', 'select a from t where b = 7 group by (?)'],
        ['select a from t where b = ? group by rollup (?)', 'select a from t where b = 7 group by rollup (?)'],
        ['select a from t where b = ? group by distinct ?', 'select a from t where b = 7 group by distinct ?'],
        ['select a from t where b = ? order siblings by ?', 'select a from t where b = 7 order siblings by ?'],
        ['select a from t where b = ? order by coalesce(a, ?)', 'select a from t where b = 7 order by coalesce(a, ?)'],
        ['select a from t where b = ? order by t.offset, ?', 'select a from t where b = 7 order by t.offset, ?'],
        ['select a + ?, b from t group by grouping sets ((a), (b, ?))', 'select a + 7, b from t group by grouping sets ((a), (b, ?))']
    ]) {
        assert.deepEqual(filled(sql, ['7', '2']), [expected, 1], sql);
    }
    assert.deepEqual(filled('select a from t order by a limit ?, ?', ['7', '2']), ['select a from t order by a limit 7, 2', 0]);
    assert.deepEqual(filled('select rank() over (order by a), ? from t group by a having b in (?)', ['7', '2']),
        ['select rank() over (order by a), 7 from t group by a having b in (2)', 0]);
    assert.deepEqual(filled('select distinct on (a, ?) b, ? from t', ['1', '7']), ['select distinct on (a, ?) b, 7 from t', 1]);
    assert.deepEqual(filled('select a from t order by (select b from u where c = ?), ?', ['7', '2']),
        ['select a from t order by (select b from u where c = 7), ?', 1]);
});

// Spring Data writes it behind the LIKE of every StartingWith, EndingWith and Containing
test('a backslash that is the escape character of a LIKE does not end the reading', () => {
    const like = (value, escape) => `select a from t where b like ${value} escape ${escape} and c = ${value === '?' ? '?' : 5}`;
    const plain = String.raw`'\'`;
    const doubled = String.raw`'\\'`;
    for (const [escape, products] of [
        [plain, ['POSTGRESQL', 'H2', 'HSQLDB', 'SQLITE', 'ORACLE', 'SQLSERVER', 'DERBY']], [doubled, ['MYSQL', 'MARIADB']]
    ]) {
        for (const dbSystem of products) {
            assert.deepEqual(filled(like('?', escape), ["'x%'", '5'], {dbSystem}), [like("'x%'", escape), 0], dbSystem);
        }
    }
    for (const [escape, dbSystem] of [[doubled, 'H2'], [plain, 'MYSQL'], [plain, null], [doubled, 'postgresql'],
        [String.raw`'\''`, 'H2'], [String.raw`'\a'`, 'H2']]) {
        assert.deepEqual(filled(like('?', escape), ["'x%'", '5'], {dbSystem}), [like('?', escape), null], `${escape} on ${dbSystem}`);
    }
    // SqlLiteralMasker masks behind each of these
    for (const before of ['', 'escape || ', 'escape /* x */ ', 'escape', 'escaped ', 'x_escape ', '€escape ', 'escape\u2003',
        ':escape ', '@escape ', '"escape" ', 't.escape ', 't. /* x */ escape ']) {
        const sql = `select a ${before}${plain}, ?`;
        assert.deepEqual(filled(sql, ['5']), [sql, null], sql);
    }
    assert.deepEqual(filled(`select a from t where b like "t"."c" ESCAPE\t\n ${plain} and d = ?`, ['5']),
        [`select a from t where b like "t"."c" ESCAPE\t\n ${plain} and d = 5`, 0]);
});

test('names and subscripts in brackets or backticks leave the placeholders beside them', () => {
    for (const sql of ['select `a-b`.`c` from t where d = ', 'select [Order Id] from t where d = ', 'select a[1] from t where d = ',
        'select v$session, a$b from t where d = ']) {
        assert.deepEqual(filled(`${sql}?`, ['5']), [`${sql}5`, 0], sql);
    }
});

test('where the databases read a text differently nothing is filled, and nobody counts', () => {
    for (const sql of [
        String.raw`select 'a\', ?, 'b'`, String.raw`select "a\", ?`,
        'select 1 --?', 'select 1 --5\n, ?', 'select 1 -- a\rb, ?', 'select 1 # why, ?', "select a #>> '{b}', ?",
        'select 1 // a, ?', 'select /*! ? */ 1', 'select /*M! ? */ 1', 'select /* a /* b */ ? */ 1',
        'select $$a?$$, ?', 'select $t$ ? $t$', "select q'[it's ?]', ?", "select nq'{?}'", 'select `a?`, ?', 'select [a?], ?',
        'select array[?]', "select 'open ?", 'select "open ?', 'select `open ?', 'select /* open ?', 'select ?1, ?2', 'select ?a',
        'select a?', "select ?'a'", "select 'a'?", 'select a.?', 'select @?', 'select ???',
        "select ? 'b'", "select 'b' ?", 'select ? ?'
    ]) {
        const values = Array(sql.split('?').length - 1).fill('1');
        for (let count = 1; count <= values.length; count++) {
            assert.deepEqual(filled(sql, values.slice(0, count)), [sql, null], `${sql} with ${count}`);
        }
    }
});

test('a long statement is read in no time', () => {
    const sql = `select ${"'a''b', \"c\", (?), ".repeat(1_000)}1`;
    assert.equal(filled(sql, Array(1_000).fill('1'))[1], 0);
    const open = `select '${"''".repeat(8_000)}`;
    const nested = `select /*${'*'.repeat(16_000)}`;
    const started = performance.now();
    filled(open, ['1']);
    filled(nested, ['1']);
    assert.ok(performance.now() - started < 1_000);
});

test('statementFromTrace takes the data source the server matched', () => {
    const trace = traceOf('select 1', [], {matched: 'orders'});

    assert.equal(statementFromTrace(trace, 'q1').dataSource, 'orders');
    assert.equal(statementFromTrace(traceOf('select 1', [], {matched: 'inventoryDataSource', orphaned: true}), 'q1').dataSource,
        'inventoryDataSource', 'a subtree whose root has not arrived');
});

test('noMatchOnTheServerMeansNoDataSource', () => {
    // call is null on a server that found no match, and everywhere on one without actuator
    for (const matched of [undefined, null]) {
        assert.equal(statementFromTrace(traceOf('select 1', [], {matched}), 'q1').dataSource, null);
    }
    const bare = traceOf('select 1');
    delete bare.data.rootSpan.children[0].children[0].call;
    assert.equal(statementFromTrace(bare, 'q1').dataSource, null, 'a span without call at all');
    bare.data.rootSpan = null;
    delete bare.data.orphans;
    assert.equal(statementFromTrace(bare, 'q1').dataSource, null, 'a trace without a tree');
});

test('the note says what is left to do', () => {
    const captured = {sql: 'select ?', poolName: 'orders-db', dataSource: 'dataSource', remaining: 0, incomplete: false};
    const known = [{name: 'dataSource', poolName: 'orders-db'}];
    const note = (changes, sources = known) => openingNote({...captured, ...changes}, {sources, maskLiteral: MASK, locale: 'en-US'});

    assert.equal(note({}), 'Opened from a trace. Nothing has run.');
    assert.match(note({remaining: 1}), /1 value is left to fill in, shown as \?\./);
    assert.match(note({remaining: 1234}), /1,234 values are left to fill in, each shown as \?\./);
    assert.match(note({remaining: null}), /Peekaboot cannot tell which \? stand for a value\. Fill those in\./);
    assert.match(note({incomplete: true, remaining: 1}), /incomplete/);
    assert.doesNotMatch(note({incomplete: true, remaining: 1}), /left to fill in/);
    assert.match(note({sql: `select '${MASK}'`}), /masked as \*{6}/);
    assert.match(note({poolName: 'gone', dataSource: null}), /ran on “gone”, which matches no single data source here\. Check the selected one/);
    assert.match(note({poolName: null, dataSource: null}), /does not name the data source/);
});

test('theNoteSaysNoSingleSourceMatchesWhenTheServerFoundNone', () => {
    const captured = {sql: 'select 1', poolName: 'orders-db', dataSource: null, remaining: 0, incomplete: false};
    // the pool name fits a source on the list, but the server's rule decides
    const sources = [{name: 'dataSource', poolName: 'orders-db'}];

    assert.match(openingNote(captured, {sources, maskLiteral: MASK}), /ran on “orders-db”, which matches no single data source here/);
});

test('theNoteIsSilentOnACertainMatch', () => {
    const captured = {sql: 'select 1', poolName: 'orders-db', dataSource: 'inventoryDataSource', remaining: 0, incomplete: false};
    const sources = [{name: 'inventoryDataSource', poolName: 'orders-db'}, {name: 'dataSource', poolName: 'HikariPool-1'}];

    assert.equal(openingNote(captured, {sources, maskLiteral: MASK}), 'Opened from a trace. Nothing has run.');
});

test('theNoteIsSilentOnAMatchBeforeTheDataSourcesAreKnown', () => {
    const captured = {sql: 'select 1', poolName: 'orders-db', dataSource: 'inventoryDataSource', remaining: 0, incomplete: false};

    assert.equal(openingNote(captured, {sources: null, maskLiteral: MASK}), 'Opened from a trace. Nothing has run.');
});

test('theNoteWarnsWhenTheMatchCanBeAnotherSourcesDatabase', () => {
    const captured = {sql: 'select 1', poolName: 'orders', dataSource: 'orders', remaining: 0, incomplete: false};
    const orders = {name: 'orders', poolName: 'HikariPool-1'};
    const note = other => openingNote(captured, {sources: [orders, other], maskLiteral: MASK});

    assert.equal(note({name: 'inventory', poolName: 'HikariPool-2'}), 'Opened from a trace. Nothing has run. '
        + 'The query ran on “orders”, which can also be the database of another data source. Check the selected one before you run it.');
    assert.equal(note({name: 'inventory', poolName: 'inventory-db'}), 'Opened from a trace. Nothing has run.');
});

const EARLIER_RUN = 'The trace is from an earlier run. Peekaboot matched the query to this run’s data sources.';

test('theNoteSaysAnEarlierRunsMatchIsAgainstThisRun', () => {
    const captured = {sql: 'select 1', poolName: 'orders-db', dataSource: 'dataSource', earlierRun: true, remaining: 0, incomplete: false};
    const sources = [{name: 'dataSource', poolName: 'orders-db'}, {name: 'inventory', poolName: 'inventory-db'}];

    assert.equal(openingNote(captured, {sources, maskLiteral: MASK}), `Opened from a trace. Nothing has run. ${EARLIER_RUN}`);
    assert.equal(openingNote(captured, {sources: null, maskLiteral: MASK}), `Opened from a trace. Nothing has run. ${EARLIER_RUN}`,
        'before the data sources are known');
    const unnamed = [{name: 'orders', poolName: 'HikariPool-1'}, {name: 'inventory', poolName: 'HikariPool-2'}];
    assert.equal(openingNote({...captured, poolName: 'orders', dataSource: 'orders'}, {sources: unnamed, maskLiteral: MASK}),
        `Opened from a trace. Nothing has run. ${EARLIER_RUN} The query ran on “orders”, which can also be the database of another `
        + 'data source. Check the selected one before you run it.');
});

test('theNoteSaysNoSingleSourceMatchesOnAnEarlierRunWithoutAMatch', () => {
    const captured = {sql: 'select 1', poolName: 'orders-db', dataSource: null, earlierRun: true, remaining: 0, incomplete: false};

    assert.equal(openingNote(captured, {sources: [{name: 'dataSource', poolName: 'orders-db'}], maskLiteral: MASK}),
        'Opened from a trace. Nothing has run. The query ran on “orders-db”, which matches no single data source here. '
        + 'Check the selected one before you run it.');
});

test('without the list of data sources the note does not claim there is no match', () => {
    const captured = {sql: 'select 1', poolName: 'orders-db', dataSource: null, remaining: 0, incomplete: false};

    assert.equal(openingNote(captured, {sources: null, maskLiteral: MASK}),
        'Opened from a trace. Nothing has run. The query ran on “orders-db”. Check the selected data source before you run it.');
});
