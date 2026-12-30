import { apiFetch } from "./client";
import type { PresignedUploadResponse } from "../types/flyck";

export async function uploadMediaViaPresignedPut(
  category: string,
  payload: Blob,
  filename: string,
  contentType: string,
): Promise<PresignedUploadResponse> {
  const presigned = await apiFetch<PresignedUploadResponse>("/media/presign", {
    method: "POST",
    body: JSON.stringify({ category, filename, contentType }),
  });

  const putRes = await fetch(presigned.uploadUrl, {
    method: "PUT",
    headers: {
      "Content-Type": contentType,
    },
    body: payload,
  });

  if (!putRes.ok) {
    throw new Error(`Media upload failed (${putRes.status})`);
  }

  return presigned;
}
