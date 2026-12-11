const json = (data, status = 200) => Response.json(data, {
    status, headers: { "Cache-Control": "no-store" }
});

export default {
    async fetch(request, env) {
        const url = new URL(request.url);
        if (url.pathname !== "/images") return json({ error: "Not found" }, 404);
        if (request.method !== "GET") return json({ error: "Method not allowed" }, 405);

        const query = url.searchParams.get("q")?.trim() ?? "";
        const page = Number(url.searchParams.get("page") ?? "1");
        if (query.length < 2 || query.length > 240 || !Number.isInteger(page) || page < 1 || page > 10) {
            return json({ error: "Invalid search" }, 400);
        }
        if (!env.SERPER_API_KEY || !env.PER_CLIENT || !env.UPSTREAM_LIMIT) {
            return json({ error: "Proxy unavailable" }, 503);
        }
        const client = request.headers.get("CF-Connecting-IP") ?? "unknown";
        const allowed = await env.PER_CLIENT.limit({ key: client });
        if (!allowed.success) return json({ error: "Search rate limit reached" }, 429);
        const budget = await env.UPSTREAM_LIMIT.limit({ key: "image-search" });
        if (!budget.success) return json({ error: "Provider rate limit reached" }, 429);

        try {
            const response = await fetch("https://google.serper.dev/images", {
                method: "POST",
                headers: { "X-API-KEY": env.SERPER_API_KEY, "Content-Type": "application/json" },
                body: JSON.stringify({ q: query, page }),
                redirect: "error",
                signal: AbortSignal.timeout(6500)
            });
            if (response.status === 429) return json({ error: "Provider rate limit reached" }, 429);
            if (!response.ok) return json({ error: "Image provider failed" }, 502);
            const data = await response.json();
            if (!Array.isArray(data.images)) return json({ error: "Invalid provider response" }, 502);
            const fields = ["title", "imageUrl", "thumbnailUrl", "link", "imageWidth", "imageHeight", "description"];
            const images = data.images.slice(0, 40).filter(row => row && typeof row === "object").map(row =>
                Object.fromEntries(fields.filter(key => typeof row[key] === "string" || typeof row[key] === "number")
                    .map(key => [key, typeof row[key] === "string" ? row[key].slice(0, 2048) : row[key]])));
            return json({ images });
        } catch {
            return json({ error: "Image provider unavailable" }, 502);
        }
    }
};
