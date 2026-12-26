import assert from 'node:assert/strict';
import test from 'node:test';

import {createStudioApi, failureText} from '../../main/resources/META-INF/peekaboot/ui/dashboard/sql-studio/studio-api.js';
import {clientOf} from './local-server.mjs';

const HEADER = 'x-xsrf-token';
const RUN = {id: 'a', dataSource: 'dataSource', sql: 'select 1', commit: false};
const REFUSED = {status: 422, body: {status: 422, detail: 'No COMMIT here.', sqlState: null, vendorCode: null}};
const MAY_HAVE_RUN = 'It may have taken effect all the same.';

/** An application whose CSRF protection takes a post with `accepted` alone; null takes everything, and hands out no token. */
function application({accepted, offered = 'from-the-route', refusal = {status: 403, body: ''}, answer = {body: {}}}) {
    return ({method, path, headers}) => {
        if (path.endsWith('/csrf')) {
            return {body: accepted === null ? {headerName: null, token: null} : {headerName: HEADER, token: offered}};
        }
        return method === 'GET' || accepted === null || headers[HEADER] === accepted ? answer : refusal;
    };
}

const routes = requests => requests.map(({path}) => path.split('/').at(-1));

test('every request says it comes from the page', async t => {
    const {client, requests} = await clientOf(t, application({accepted: null}));
    const api = createStudioApi(client, {cookies: () => ''});

    await api.get('/data-sources');
    await api.post('/run', RUN);

    assert.deepEqual(requests.map(({headers}) => headers['x-peekaboot-sql-studio']), ['1', '1', '1']);
});

test('a read takes its parameters and still says it comes from the page', async t => {
    const {client, requests} = await clientOf(t, application({accepted: null}));

    await createStudioApi(client, {cookies: () => ''}).get('/data-sources/match', {params: {trace: 't1', span: 'a&b'}});

    assert.equal(requests[0].path.split('/').slice(-2).join('/'), 'data-sources/match?trace=t1&span=a%26b');
    assert.equal(requests[0].headers['x-peekaboot-sql-studio'], '1');
});

test('the token is asked for before the first post and never again', async t => {
    const {client, requests} = await clientOf(t, application({accepted: 'from-the-route'}));
    const api = createStudioApi(client, {cookies: () => ''});

    await api.get('/data-sources');
    await api.post('/run', RUN);
    await api.post('/count', RUN);

    assert.deepEqual(routes(requests), ['data-sources', 'csrf', 'run', 'count']);
});

test('without CSRF protection no token is sent', async t => {
    const {client, requests} = await clientOf(t, application({accepted: null}));

    await createStudioApi(client, {cookies: () => 'XSRF-TOKEN=stray'}).post('/run', RUN);

    assert.ok(!Object.values(requests.at(-1).headers).some(value => value === 'null' || value === 'stray'));
});

[401, 403].forEach(status => test(`a token refused with ${status} is followed by the cookie's value once`, async t => {
    const {client, requests} = await clientOf(t, application({accepted: 'raw-1', refusal: {status, body: ''}}));
    const api = createStudioApi(client, {cookies: () => 'theme=dark; XSRF-TOKEN=raw-1'});

    await api.post('/run', RUN);
    assert.deepEqual(routes(requests), ['csrf', 'run', 'run']);

    // it is known by now which value the application takes
    await api.post('/run', RUN);
    assert.deepEqual(routes(requests), ['csrf', 'run', 'run', 'run']);
}));

test('a statement refused after the cookie passed is not taken for a CSRF refusal', async t => {
    const {client, requests} = await clientOf(t, application({accepted: 'raw-1', answer: REFUSED}));
    const api = createStudioApi(client, {cookies: () => 'XSRF-TOKEN=raw-1'});

    await assert.rejects(api.post('/run', RUN), error => failureText(error) === 'No COMMIT here.');
    assert.deepEqual(routes(requests), ['csrf', 'run', 'run']);
});

test('with the cookie refused too, the error names CSRF and the next post asks for a new token', async t => {
    const {client, requests} = await clientOf(t, application({accepted: 'neither'}));
    const api = createStudioApi(client, {cookies: () => 'XSRF-TOKEN=raw-1'});

    await assert.rejects(api.post('/run', RUN), error => /HTTP 403.*CSRF/s.test(failureText(error)));
    assert.deepEqual(routes(requests), ['csrf', 'run', 'run']);

    await assert.rejects(api.post('/run', RUN));
    assert.deepEqual(routes(requests).slice(3), ['csrf', 'run', 'run']);
});

test('a refusal by Peekaboot itself is not retried', async t => {
    const refusal = {status: 403, body: {detail: 'Only from its own page.', reason: 'own-page-only'}};
    const {client, requests} = await clientOf(t, application({accepted: 'neither', refusal}));
    const api = createStudioApi(client, {cookies: () => 'XSRF-TOKEN=raw-1'});

    await assert.rejects(api.post('/run', RUN), error => failureText(error) === 'Only from its own page.');
    assert.deepEqual(routes(requests), ['csrf', 'run']);
});

test('a refusal without CSRF protection does not blame it', async t => {
    const forbidden = {status: 403, body: {detail: 'Sign in.'}};
    const {client} = await clientOf(t, application({accepted: null, answer: forbidden}));

    await assert.rejects(createStudioApi(client, {cookies: () => ''}).post('/run', RUN),
        error => failureText(error) === 'Sign in.');
});

test('a problem speaks for itself, whatever may have run', () => {
    const problem = {detail: 'The statement was cancelled.'};

    assert.equal(failureText({status: 409, problem}, {commit: true}), 'The statement was cancelled.');
});

test('no answer to a run leaves open whether it took effect', async t => {
    const {client} = await clientOf(t, ({path}) => (path.endsWith('/csrf')
        ? {body: {headerName: null, token: null}}
        : {status: 502, body: '<h1>Bad Gateway</h1>'}));
    const api = createStudioApi(client, {cookies: () => ''});

    await assert.rejects(api.post('/run', RUN), error => {
        const text = failureText(error, {commit: true});
        return text.startsWith('HTTP 502') && text.endsWith(MAY_HAVE_RUN);
    });
    assert.ok(failureText(new TypeError('Failed to fetch'), {commit: true}).endsWith(MAY_HAVE_RUN));
    assert.ok(!failureText(new TypeError('Failed to fetch')).includes(MAY_HAVE_RUN));
});

test('no answer to a run without a commit says that nothing was to be committed', () => {
    const text = failureText(new TypeError('Failed to fetch'), {commit: false});

    assert.ok(text.endsWith('The statement may have run. SQL Studio does not commit its changes.'), text);
    assert.ok(!text.includes(MAY_HAVE_RUN), text);
});

test('a statement that never left the page did not run', async t => {
    const {client} = await clientOf(t, () => ({status: 502, body: ''}));

    await assert.rejects(createStudioApi(client, {cookies: () => ''}).post('/run', RUN),
        error => !failureText(error, {commit: true}).includes(MAY_HAVE_RUN));
});
