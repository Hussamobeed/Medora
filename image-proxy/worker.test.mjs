import { test } from "node:test";
import assert from "node:assert/strict";
import worker from "./worker.mjs";

test("proxy validates input and keeps vendor credentials upstream", async (t) => {
    const allow = { limit: async () => ({ success: true }) };
    const env = { SERPER_API_KEY: "test-key", PER_CLIENT: allow, UPSTREAM_LIMIT: allow };
    const endpoint = "https://medora-proxy.example/images";
    t.mock.method(globalThis, "fetch", async (url, config) => {
        assert.equal(url, "https://google.serper.dev/images");
        assert.equal(config.headers["X-API-KEY"], "test-key");
        assert.deepEqual(JSON.parse(config.body), { q: "human incus anatomy", page: 2 });
        return Response.json({ images: [{ title: "Incus", imageUrl: "https://atlas.example/figure.png",
            link: "https://atlas.example/ear", vendorExtra: "discard" }] });
    });
    assert.equal((await worker.fetch(new Request(endpoint), env)).status, 400);
    assert.equal((await worker.fetch(new Request(endpoint + "?q=incus"), {})).status, 503);
    const blocked = { ...env, PER_CLIENT: { limit: async () => ({ success: false }) } };
    assert.equal((await worker.fetch(new Request(endpoint + "?q=incus"), blocked)).status, 429);
    const response = await worker.fetch(new Request(endpoint + "?q=human+incus+anatomy&page=2"), env);
    const data = await response.json();
    assert.equal(data.images[0].link, "https://atlas.example/ear");
    assert.equal(data.images[0].vendorExtra, undefined);
});
