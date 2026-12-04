import "server-only";

/**
 * CSRF protection for the website's own state-changing routes (ID-2). The session cookie is
 * SameSite=Lax, so other sites can't send it with a POST; on top of that every POST must come from this
 * website's own pages: the Origin header (or, when a browser leaves it out, Sec-Fetch-Site) must match.
 */
export function isSameOriginPost(request: Request): boolean {
  if (request.method !== "POST") {
    return false;
  }
  const expected = new URL(process.env.APP_BASE_URL ?? "http://localhost:3000").origin;
  const origin = request.headers.get("origin");
  if (origin !== null) {
    return origin === expected;
  }
  return request.headers.get("sec-fetch-site") === "same-origin";
}
