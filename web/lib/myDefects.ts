/**
 * A resident's defect report (WEB-116b): what the form sends, when a photograph was captured, and the lines of one's
 * own reports. Pure: no import but the pure helpers, so it is tested on Node's own runner. Status, urgency class, due
 * day and overdue are the API's; the web decides none of them.
 */
import { DEFECT, URGENCY } from "./maintenance.ts";
import { sofiaInstant, sofiaTime } from "./sofia.ts";
import { day } from "./statement.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];

/**
 * The capture time a JPEG's own metadata records (EXIF DateTimeOriginal), as an instant — read, the bytes untouched.
 * A camera that writes no offset wrote its wall clock, read as Sofia's (PM-SYS-004). None, or not a JPEG → null.
 */
// Rule: PM-DOC-009
export function exifCapturedAt(bytes: Uint8Array): string | null {
  try {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    if (view.getUint16(0) !== 0xffd8) return null;
    for (let at = 2; view.getUint8(at) === 0xff; at += 2 + view.getUint16(at + 2)) {
      if (view.getUint8(at + 1) === 0xda) return null;                             // the image itself: no more headers
      if (view.getUint8(at + 1) !== 0xe1 || view.getUint32(at + 4) !== 0x45786966) continue;
      const tiff = at + 10;
      const little = view.getUint16(tiff) === 0x4949;
      const u32 = (o: number) => view.getUint32(tiff + o, little);
      const entry = (ifd: number, tag: number) => {
        for (let i = 0; i < view.getUint16(tiff + ifd, little); i++) {
          if (view.getUint16(tiff + ifd + 2 + i * 12, little) === tag) return ifd + 2 + i * 12;
        }
        return null;
      };
      const ascii = (e: number | null, length: number) =>
        e === null ? "" : String.fromCharCode(...bytes.subarray(tiff + u32(e + 8), tiff + u32(e + 8) + length));
      const pointer = entry(u32(4), 0x8769);
      if (pointer === null) return null;
      const exif = u32(pointer + 8);
      const m = /^(\d{4}):(\d{2}):(\d{2}) (\d{2}:\d{2}:\d{2})$/.exec(ascii(entry(exif, 0x9003), 19));
      if (!m) return null;
      const local = `${m[1]}-${m[2]}-${m[3]}T${m[4]}`;
      const offset = ascii(entry(exif, 0x9011), 6);
      if (!/^[+-]\d{2}:\d{2}$/.test(offset)) return sofiaInstant(local);
      const at_ = Date.parse(local + offset);
      return Number.isNaN(at_) ? null : new Date(at_).toISOString();
    }
    return null;
  } catch {
    return null;                                                                   // truncated or malformed: no metadata
  }
}

export type Capture = { capturedAt: string; said: string };

/** A photograph's capture time: the file's own, else the one the person chose — and which of the two it is, said. */
// Rule: PM-DOC-009
export function captureOf(bytes: Uint8Array, chosen: string): Capture | null {
  const own = exifCapturedAt(bytes);
  const capturedAt = own ?? sofiaInstant(chosen);
  return capturedAt ? { capturedAt, said: `${sofiaTime(capturedAt)} (${own ? "от снимката" : "посочено от вас"})` } : null;
}

/** Where and what: one of one's own units or a named common part, never both; photographs are added once stored. */
// Rule: PM-MNT-014
export function reportOf(unit: string, commonPart: string, description: string): Omit<S["ReportDefect"], "photoDocumentIds"> | { refused: string } {
  const [unitId, part, what] = [unit.trim(), commonPart.trim(), description.trim()];
  if (!unitId === !part) return { refused: "Посочете едно от двете: ваш обект или обща част." };
  if (!what) return { refused: "Опишете дефекта." };
  return unitId ? { unitId, description: what } : { commonPart: part, description: what };
}

/** One's own reports, newest first, as the API reads them: where, what, status, urgency, due day and overdue. */
// Rule: PM-MNT-014
export function myDefectLines(reports: S["DefectReport"][], unitName: (id: string) => string | undefined) {
  return [...reports]
    .sort((a, b) => (a.reportedOn < b.reportedOn ? 1 : a.reportedOn > b.reportedOn ? -1 : 0))
    .map((r) => ({
      id: r.defectReportId,
      what: r.description,
      how: [
        day(r.reportedOn),
        r.unitId ? unitName(r.unitId) ?? "обект" : r.commonPart,
        r.urgency ? URGENCY[r.urgency] : "още не е класифициран",
        r.dueOn ? `срок ${day(r.dueOn)}` : null,
      ].filter(Boolean).join(" · "),
      status: DEFECT[r.status],
      overdue: r.overdue,
      photos: r.photoDocumentIds,
    }));
}

/** Rule: PM-MNT-014, PM-SEC-002 — whether a document is a photograph of one of the reports the API gave as one's own. */
// Rule: PM-MNT-014, PM-SEC-002
export const ownPhoto = (reports: S["DefectReport"][], documentId: string): boolean => reports.some((r) => r.photoDocumentIds.includes(documentId));

/** Where this server serves one's own photograph from: the browser never calls `api`. */
export const photoHref = (entranceId: string, documentId: string): string =>
  `/my/building/${encodeURIComponent(entranceId)}/defects/photo/${encodeURIComponent(documentId)}`;

/** The media types shown in a page: raster pictures only, so nothing stored runs as markup on this origin (SVG does not). */
export const SHOWN_PHOTO = /^image\/(jpeg|png|webp|gif|avif|heic|heif)$/;
