/**
 * FND-17 (#21, SEC-14): security headers on every website response, and the Content Security Policy
 * (strict, with a per-request nonce: founder decision). Static headers go on every path through
 * next.config.ts; the proxy adds them again on answers it writes itself, plus the CSP.
 */
export type HeaderOptions = { production: boolean; https: boolean };

export function headerOptionsFromEnv(env: Record<string, string | undefined> = process.env): HeaderOptions {
  return {
    production: env.NODE_ENV === "production",
    https: (env.APP_BASE_URL ?? "").startsWith("https://"),
  };
}

/** Headers that are the same on every response. */
export function staticSecurityHeaders(options: HeaderOptions): Record<string, string> {
  const headers: Record<string, string> = {
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "strict-origin-when-cross-origin",
    "Permissions-Policy": "camera=(), microphone=(), geolocation=(), payment=(), usb=()",
    "Cross-Origin-Opener-Policy": "same-origin",
  };
  if (options.https) {
    headers["Strict-Transport-Security"] = "max-age=31536000; includeSubDomains";
  }
  return headers;
}

/**
 * Only FleetOps's own scripts run: those carrying this request's nonce, and what they load
 * ('strict-dynamic'). Forms may post to FleetOps, and sign-out continues to the identity provider.
 * Development adds 'unsafe-eval' (React's development tools need it); production never does.
 */
export function contentSecurityPolicy(nonce: string, identityOrigin: string | null, options: HeaderOptions): string {
  const directives = [
    "default-src 'self'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${options.production ? "" : " 'unsafe-eval'"}`,
    `style-src 'self' 'nonce-${nonce}'`,
    "img-src 'self' data:",
    "font-src 'self'",
    "connect-src 'self'",
    "object-src 'none'",
    "base-uri 'none'",
    "frame-ancestors 'none'",
    `form-action 'self'${identityOrigin ? ` ${identityOrigin}` : ""}`,
  ];
  if (options.https) {
    directives.push("upgrade-insecure-requests");
  }
  return directives.join("; ");
}

/** A fresh nonce for one response (128 random bits, base64). */
export function newNonce(): string {
  return Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString("base64");
}
