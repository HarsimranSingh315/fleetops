import { NextResponse } from "next/server";

import { apiDownload, NotSignedIn } from "@/lib/fleetops-api";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const TYPES = new Set(["application/pdf", "image/jpeg", "image/png"]);

/**
 * Download a document (WF-03 slice B, #91) for the signed-in person; the API checks they may see the load.
 * Always a download, never shown inside FleetOps' own pages: the browser keeps it out of this site's origin
 * (sandbox), doesn't guess the type (nosniff), and doesn't keep a copy (no-store).
 */
export async function GET(request: Request) {
  const url = new URL(request.url);
  const loadId = (url.searchParams.get("loadId") ?? "").toLowerCase();
  const documentId = (url.searchParams.get("documentId") ?? "").toLowerCase();
  if (!UUID.test(loadId) || !UUID.test(documentId)) {
    return new NextResponse("Not found", { status: 404 });
  }
  try {
    const result = await apiDownload(`/api/v1/loads/${loadId}/documents/${documentId}/content`);
    if (!result.ok) {
      const status = result.status === 403 || result.status === 404 ? 404 : 503;
      return new NextResponse(status === 404 ? "Not found" : "Try again in a minute.", { status });
    }
    const type = (result.contentType.split(";")[0] ?? "").trim().toLowerCase();
    return new NextResponse(result.body, {
      status: 200,
      headers: {
        "Content-Type": TYPES.has(type) ? type : "application/octet-stream",
        "Content-Disposition": result.disposition.startsWith("attachment") ? result.disposition : "attachment",
        "X-Content-Type-Options": "nosniff",
        "Content-Security-Policy": "default-src 'none'; frame-ancestors 'none'; sandbox",
        "Cache-Control": "private, no-store",
      },
    });
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/dispatch", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
