import { NextResponse } from "next/server";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { isSameOriginPost } from "@/lib/csrf";
import { checkFile, uploadEndpoint } from "@/lib/documents";
import { apiUpload, NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

/**
 * PB-02b.3: upload a document or receipt to a delivered load from its charges or problems page (DOC-07 office
 * upload). The file goes straight on to the API, which reads its type from the content, virus-scans it and only then
 * stores it as the next version of its type (DOC-01, DOC-02, DOC-04); a refused or failed upload stores nothing and
 * leaves the load's documents, and every charge's or problem's evidence, as they were. The form's idempotency key
 * (CR-14) makes a retry of the same file safe: it is stored once.
 *
 * The upload box sends with `Accept: application/json` (so it can show progress) and gets JSON back; a plain form
 * post (no JavaScript) is redirected back to the page with a fixed code. The file's name never goes into a URL.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const wantsJson = (request.headers.get("accept") ?? "").includes("application/json");
  let form: FormData;
  try {
    form = await request.formData();
  } catch {
    return wantsJson ? NextResponse.json({ ok: false, code: "invalid-request" }, { status: 400 }) : redirect("/work");
  }
  const text = (name: string) => String(form.get(name) ?? "").trim();
  const loadId = text("loadId").toLowerCase();
  const idempotencyKey = text("idempotencyKey").toLowerCase();
  const documentType = text("documentType");
  const page = text("origin") === "problems" ? "problems" : "charges";
  const file = form.get("file");
  const home = UUID.test(loadId) ? `/${page}/${loadId}` : "/work";

  const answer = (status: number, code: string) =>
    wantsJson ? NextResponse.json({ ok: false, code }, { status }) : redirect(`${home}?uploadError=${code}#documents`);

  const auth = getAuth();
  if (!auth) return answer(503, "unavailable");
  const session = await auth.client.getSession().catch(() => null);
  if (!session) {
    return wantsJson
      ? NextResponse.json({ ok: false, code: "signed-out" }, { status: 401 })
      : redirect(`/auth/login?returnTo=${encodeURIComponent(home)}`);
  }
  if (!UUID.test(loadId) || !UUID_V4.test(idempotencyKey)) return answer(400, "invalid-request");
  const fileProblem = checkFile(file instanceof File ? { name: file.name, size: file.size, type: file.type } : null);
  if (fileProblem) return answer(fileProblem === "file-too-large" ? 413 : 400, fileProblem);

  try {
    // Which upload this person uses for this type (the API checks the permission again).
    const me = await getMe();
    const organizationId = fleetopsOf(session).organizationId ?? null;
    const membership = me.kind === "ok" ? me.data.memberships.find((m) => m.organizationId === organizationId) : undefined;
    const endpoint = membership ? uploadEndpoint(documentType, membership.permissions) : null;
    if (!membership) return answer(400, "organization-required");
    if (!endpoint) return answer(documentType ? 403 : 400, documentType ? "not-allowed" : "invalid-document-type");

    const result = await apiUpload<{ documentId: string; documentType: string; version: number }>(
      `/api/v1/loads/${loadId}/${endpoint}`,
      file as File,
      { documentType },
      { idempotencyKey },
    );
    if (!result.ok) {
      // A server failure is "unavailable" (nothing changed); a refusal keeps the API's own code.
      const failure = result.status >= 500 && result.code !== "scanner-unavailable";
      return answer(failure ? 502 : result.status, failure ? "unavailable" : result.code);
    }
    const stored = result.data;
    return wantsJson
      ? NextResponse.json({ ok: true, documentId: stored?.documentId ?? null, documentType, version: stored?.version ?? null })
      : redirect(`${home}?uploaded=${stored?.documentId ?? "yes"}#documents`);
  } catch (error) {
    if (error instanceof NotSignedIn) {
      return wantsJson
        ? NextResponse.json({ ok: false, code: "signed-out" }, { status: 401 })
        : redirect(`/auth/login?returnTo=${encodeURIComponent(home)}`);
    }
    return answer(503, "unavailable");
  }
}

function redirect(path: string) {
  return NextResponse.redirect(new URL(path, process.env.APP_BASE_URL), 303);
}
