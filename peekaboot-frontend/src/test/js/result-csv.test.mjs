import assert from 'node:assert/strict';
import test from 'node:test';

import {resultCsv} from '../../main/resources/META-INF/peekaboot/ui/dashboard/sql-studio/result-csv.js';

const text = value => ({text: value, cut: false, binaryBytes: null});

test('commas, quotes and newlines are quoted', () => {
    const columns = [{name: 'a,b', type: 'TEXT'}, {name: 'n', type: 'INTEGER'}];
    const rows = [[text('say "hi"'), text('1')], [text('two\nlines'), text('2')], [text('\r'), text('3')]];

    assert.equal(resultCsv(columns, rows),
        '"a,b",n\r\n"say ""hi""",1\r\n"two\nlines",2\r\n"\r",3');
});

test('NULL is empty, an empty text is a pair of quotes and the text NULL is itself', () => {
    const columns = ['a', 'b', 'c'].map(name => ({name, type: 'TEXT'}));

    assert.equal(resultCsv(columns, [[null, text(''), text('NULL')]]), 'a,b,c\r\n,"",NULL');
});

test('a cut text and a binary value say what they are', () => {
    const columns = [{name: 'a', type: 'TEXT'}, {name: 'b', type: 'BLOB'}];
    const rows = [[{text: 'xx', cut: true, binaryBytes: null}, {text: null, cut: false, binaryBytes: 2048}]];

    assert.equal(resultCsv(columns, rows), 'a,b\r\nxx…,binary (2048 bytes)');
});
