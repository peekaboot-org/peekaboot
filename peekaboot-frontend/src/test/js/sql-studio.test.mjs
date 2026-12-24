import assert from 'node:assert/strict';
import test from 'node:test';

import {explainRefusal, replacesAnother, timingsRefusal} from '../../main/resources/META-INF/peekaboot/ui/dashboard/tabs/sql-studio.js';

const MYSQL = {product: 'MYSQL', explain: 'TREE', timings: true, explainsChanges: false};
const MYSQL_ONLY_SELECT = 'MySQL explains only SELECT here, because Explain runs read-only.';

['INSERT into a values (1)', '  update a set b = 1', '\nDelete from a', 'replace into a values (1)'].forEach(sql =>
    test(`a database that explains no changes refuses: ${sql.trim()}`, () => {
        assert.equal(explainRefusal(MYSQL, sql), MYSQL_ONLY_SELECT);
        assert.equal(explainRefusal({...MYSQL, product: 'MARIADB'}, sql), MYSQL_ONLY_SELECT.replace('MySQL', 'MariaDB'));
        assert.equal(explainRefusal({...MYSQL, product: 'POSTGRESQL', explainsChanges: true}, sql), null);
    }));

['', 'select 1', 'updated', '/* x */ delete from a', 'with a as (select 1) select * from a'].forEach(sql =>
    test(`the server decides: '${sql}'`, () => assert.equal(explainRefusal(MYSQL, sql), null)));

test('a database without an explain says so for every statement', () => {
    const oracle = {product: 'ORACLE', explain: 'NONE', timings: false, explainsChanges: false};

    assert.equal(explainRefusal(oracle, 'select 1'), 'Explain is not available for Oracle.');
    assert.equal(explainRefusal(oracle, 'delete from a'), 'Explain is not available for Oracle.');
});

['insert into a values (1)', ' UPDATE a set b = 1', 'merge into a using b on (1 = 1)', 'values (1)', '(table a)', 'SHOW tables',
    'withdraw from a'].forEach(sql =>
    test(`real timings refuse: ${sql.trim()}`, () => assert.equal(timingsRefusal(sql),
        'Real timings run the statement, so they need a SELECT or WITH statement.')));

['', 'sel', 'select 1', ' (SELECT 1)', 'select*from a', '/* x */ delete from a', 'with a as (select 1) select * from a'].forEach(sql =>
    test(`the server decides on real timings: '${sql}'`, () => assert.equal(timingsRefusal(sql), null)));

test('a query replaces only another statement', () => {
    assert.equal(replacesAnother('select 1', 'select 2'), true);
    assert.equal(replacesAnother('select 1 ', 'select 1'), true);
    ['', ' \n\t'].forEach(blank => assert.equal(replacesAnother(blank, 'select 1'), false));
    // as the editor gives it back
    ['select 1\nfrom a', 'select 1\r\nfrom a', 'select 1\rfrom a'].forEach(sql =>
        assert.equal(replacesAnother('select 1\nfrom a', sql), false));
});
