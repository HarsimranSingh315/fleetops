import type { NextConfig } from "next";

import { headerOptionsFromEnv, staticSecurityHeaders } from "./src/lib/security-headers.ts";

const nextConfig: NextConfig = {
  poweredByHeader: false,
  // FND-17 (SEC-14): security headers on every path, static files included. The Content Security Policy
  // needs a per-request nonce, so the proxy adds it (src/proxy.ts).
  // ID-3b: the accept page never sends its address to another site. Not "no-referrer": with that, Chrome sends
  // "Origin: null" on our own form posts and the cross-site check (csrf.ts) rightly refuses them. Listed last,
  // so it wins over the general Referrer-Policy on those pages.
  async headers() {
    const all = Object.entries(staticSecurityHeaders(headerOptionsFromEnv())).map(([key, value]) => ({ key, value }));
    return [
      { source: "/:path*", headers: all },
      { source: "/invitations/:path*", headers: [{ key: "Referrer-Policy", value: "same-origin" }] },
    ];
  },
  reactStrictMode: true,
  // The project's rules for AI tools live in the root AGENTS.md; don't let Next.js write its own.
  agentRules: false,
  experimental: {
    agentUpgrade: false,
    // WF-03 slice B (DOC-01): a POD upload is up to 20 MB and passes through the proxy (src/proxy.ts), which by
    // default keeps only the first 10 MB of a request body. Just over 20 MB; the upload route refuses larger files.
    proxyClientMaxBodySize: "21mb",
  },
  // This app is its own project root. Stops Next.js picking up stray lock files in parent
  // folders (for example a package-lock.json in the home folder).
  turbopack: {
    root: process.cwd(),
  },
};

export default nextConfig;
