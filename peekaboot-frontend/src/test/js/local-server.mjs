import {createServer} from 'node:http';

import {createClient} from '../../main/resources/META-INF/peekaboot/ui/shared/api.js';

/**
 * A client of an HTTP server that lives as long as the test. `answer({method, path, headers, body})`
 * returns `{status, body}`, with an object as `body` sent as JSON and a string as it is. Every
 * request is also kept in `requests`.
 */
export async function clientOf(t, answer) {
    const requests = [];
    const server = createServer(async (request, response) => {
        const chunks = await Array.fromAsync(request);
        const received = {
            method: request.method,
            path: request.url,
            headers: request.headers,
            body: chunks.length > 0 ? JSON.parse(Buffer.concat(chunks).toString()) : null
        };
        requests.push(received);
        const {status = 200, body} = answer(received);
        response.writeHead(status, {connection: 'close'});
        response.end(typeof body === 'string' ? body : JSON.stringify(body));
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    t.after(() => server.close());
    // the client reads the page's origin off it
    globalThis.window = {location: {origin: `http://127.0.0.1:${server.address().port}`}};
    return {client: createClient({basePath: '/peekaboot'}), requests};
}
