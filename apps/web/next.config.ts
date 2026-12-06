import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  poweredByHeader: false,
  // ID-3b: the accept page never sends its address to another site. Not "no-referrer": with that, Chrome sends
  // "Origin: null" on our own form posts and the cross-site check (csrf.ts) rightly refuses them.
  async headers() {
    return [{ source: "/invitations/:path*", headers: [{ key: "Referrer-Policy", value: "same-origin" }] }];
  },
  reactStrictMode: true,
  // The project's rules for AI tools live in the root AGENTS.md; don't let Next.js write its own.
  agentRules: false,
  experimental: {
    agentUpgrade: false,
  },
  // This app is its own project root. Stops Next.js picking up stray lock files in parent
  // folders (for example a package-lock.json in the home folder).
  turbopack: {
    root: process.cwd(),
  },
};

export default nextConfig;
