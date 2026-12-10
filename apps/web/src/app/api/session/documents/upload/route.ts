import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { MAX_DOCUMENT_BYTES } from "@/lib/dispatch";
import { apiUpload, NotSignedIn } from "@/lib/fleetops-api";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * Add proof of delivery to a delivered load (WF-03 slice B, #91): the file goes straight on to the API, which
 * checks its type from the content, virus-scans it, and only then stores it (DOC-01, DOC-02). With the form's
 * idempotency key (CR-14), a double click stores one version. Only fixed codes go back in the URL, never the
 * file's name.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  let form: FormData;
  try {
    form = await request.formData();
  } catch {
    return NextResponse.redirect(new URL("/dispatch?deliveryError=invalid-request", process.env.APP_BASE_URL), 303);
  }
  const loadId = String(form.get("loadId") ?? "").trim().toLowerCase();
  const idempotencyKey = String(form.get("idempotencyKey") ?? "").trim().toLowerCase();
  const file = form.get("file");
  if (!UUID.test(loadId) || !UUID_V4.test(idempotencyKey)) {
    return NextResponse.redirect(new URL("/dispatch?deliveryError=invalid-request", process.env.APP_BASE_URL), 303);
  }
  const back = (query: Record<string, string>) =>
    NextResponse.redirect(new URL(`/dispatch?${new URLSearchParams(query)}`, process.env.APP_BASE_URL), 303);
  const failed = (code: string) => back({ pod: loadId, podError: code });
  if (!(file instanceof File) || file.size === 0) {
    return failed("no-file");
  }
  if (file.size > MAX_DOCUMENT_BYTES) {
    return failed("file-too-large");
  }
  try {
    const result = await apiUpload(`/api/v1/loads/${loadId}/documents`, file, { documentType: "pod" }, { idempotencyKey });
    return result.ok ? back({ done: "pod" }) : failed(result.code);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return NextResponse.redirect(new URL("/auth/login?returnTo=/dispatch", process.env.APP_BASE_URL), 303);
    }
    throw error;
  }
}
