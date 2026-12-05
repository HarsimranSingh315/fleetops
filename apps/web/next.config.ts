import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  poweredByHeader: false,
  // ID-3b: the accept page never sends its address (or anything else) to another site.
  async headers() {
    return [{ source: "/invitations/:path*", headers: [{ key: "Referrer-Policy", value: "no-referrer" }] }];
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
