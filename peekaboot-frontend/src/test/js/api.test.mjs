import assert from 'node:assert/strict';
import test from 'node:test';

import {clientOf} from './local-server.mjs';

const PROBLEM = {type: 'about:blank', title: 'Conflict', status: 409, detail: 'Another statement is running.'};

test('post sends its body as JSON with the headers given and resolves to the answer', async t => {
    const {client, requests} = await clientOf(t, () => ({body: {count: 3}}));

    assert.deepEqual(await client.post('/api/things', {name: 'a'}, {headers: {'X-Word': 'yes'}}), {count: 3});

    const [{method, path, headers, body}] = requests;
    assert.deepEqual({method, path, body}, {method: 'POST', path: '/peekaboot/api/things', body: {name: 'a'}});
    assert.equal(headers['content-type'], 'application/json');
    assert.equal(headers['x-word'], 'yes');
});

test('a refused post rejects with the status and the problem', async t => {
    const {client} = await clientOf(t, () => ({status: 409, body: PROBLEM}));

    await assert.rejects(client.post('/api/things', {}), {message: 'HTTP 409', status: 409, problem: PROBLEM});
});

test('a refusal that is no JSON has a null problem', async t => {
    const {client} = await clientOf(t, () => ({status: 403, body: '<h1>Forbidden</h1>'}));

    await assert.rejects(client.post('/api/things', {}), {status: 403, problem: null});
});

test('two posts to one path both get their answer', async t => {
    const {client} = await clientOf(t, ({body}) => ({body}));

    const answers = await Promise.all([client.post('/api/things', {n: 1}), client.post('/api/things', {n: 2})]);

    assert.deepEqual(answers, [{n: 1}, {n: 2}]);
});

test('get sends the headers given', async t => {
    const {client, requests} = await clientOf(t, () => ({body: {}}));

    await client.get('/api/things', {headers: {'X-Word': 'yes'}});

    assert.equal(requests[0].headers['x-word'], 'yes');
});

test('a refused get rejects with the status and the problem', async t => {
    const {client} = await clientOf(t, () => ({status: 409, body: PROBLEM}));

    await assert.rejects(client.get('/api/things'), {message: 'HTTP 409', status: 409, problem: PROBLEM});
});
