"use client";

import { useEffect } from "react";

/**
 * After an upload the page updates in place, keeping everything already typed into its forms. This chooses the
 * just-uploaded document in one evidence drop-down, but only when that drop-down offers it and nothing is chosen
 * there yet: a person's own choice (or anything else they typed) is never replaced.
 */
export function ChooseOnArrival({ selectId, documentId }: { selectId: string; documentId: string | null }) {
  useEffect(() => {
    if (!documentId) return;
    const select = document.getElementById(selectId);
    if (!(select instanceof HTMLSelectElement) || select.value !== "") return;
    if ([...select.options].some((o) => o.value === documentId)) select.value = documentId;
  }, [selectId, documentId]);
  return null;
}
