import type { Metadata } from "next";

import "./globals.css";

export const metadata: Metadata = {
  title: "FleetOps",
  description: "Transportation management for Canada–US carriers (working name)",
};

/**
 * The frame every page shares: language, the skip link (UX-03) and the colours. Public pages get their own
 * header in (public)/layout.tsx; signed-in pages get the app shell in (app)/layout.tsx (FND-18). Both put the
 * page content in <main id="main">, so the skip link always has a target.
 */
export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="en-CA">
      <body className="min-h-screen font-sans antialiased">
        <a href="#main" className="skip-link">
          Skip to content
        </a>
        {children}
      </body>
    </html>
  );
}
