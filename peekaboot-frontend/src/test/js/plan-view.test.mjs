import assert from 'node:assert/strict';
import test from 'node:test';

import {decimalsText, planSteps, rowsText} from '../../main/resources/META-INF/peekaboot/ui/dashboard/sql-studio/plan-view.js';

const step = (id, ...children) => ({id, children});

test('a tree flattens to its steps in reading order, each with its depth', () => {
    const root = step(0, step(1, step(2), step(3)), step(4));

    assert.deepEqual(planSteps(root).map(({node, depth}) => [node.id, depth]), [[0, 0], [1, 1], [2, 2], [3, 2], [4, 1]]);
});

test('a lone step is a tree', () => {
    assert.deepEqual(planSteps(step(7)).map(({node, depth}) => [node.id, depth]), [[7, 0]]);
});

test('rows are whole and grouped, and a part of one is not none', () => {
    assert.equal(rowsText(3000.0000447, 'en-US'), '3,000');
    assert.equal(rowsText(52800, 'de-DE'), '52.800');
    assert.equal(rowsText(0, 'en-US'), '0');
    assert.equal(rowsText(0.25, 'en-US'), '<1');
    assert.equal(rowsText(1.6, 'en-US'), '2');
});

test('a time and a cost keep two decimals, so their column lines up', () => {
    assert.equal(decimalsText(1234.5, 'en-US'), '1,234.50');
    assert.equal(decimalsText(0.014, 'de-DE'), '0,01');
    assert.equal(decimalsText(0.004, 'en-US'), '<0.01');
    assert.equal(decimalsText(0.004, 'de-DE'), '<0,01');
    assert.equal(decimalsText(0, 'en-US'), '0.00');
});

test('what the plan does not tell is a dash', () => {
    assert.equal(rowsText(null, 'en-US'), '-');
    assert.equal(decimalsText(null, 'en-US'), '-');
});
