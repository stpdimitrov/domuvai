import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { captureOf, exifCapturedAt, myDefectLines, ownPhoto, photoHref, reportOf, SHOWN_PHOTO } from "./myDefects.ts";

/** A JPEG holding only an EXIF block with DateTimeOriginal and, when given, OffsetTimeOriginal (little-endian). */
function jpeg(taken: string, offset = ""): Uint8Array {
  const tiff = Buffer.alloc(100);
  tiff.write("II", 0); tiff.writeUInt16LE(42, 2); tiff.writeUInt32LE(8, 4);
  const entry = (at: number, tag: number, type: number, count: number, value: number) => {
    tiff.writeUInt16LE(tag, at); tiff.writeUInt16LE(type, at + 2); tiff.writeUInt32LE(count, at + 4); tiff.writeUInt32LE(value, at + 8);
  };
  tiff.writeUInt16LE(1, 8); entry(10, 0x8769, 4, 1, 26);
  tiff.writeUInt16LE(2, 26); entry(28, 0x9003, 2, 20, 56); entry(40, offset ? 0x9011 : 0x9010, 2, 7, 80);
  tiff.write(taken, 56); tiff.write(offset, 80);
  const head = Buffer.from([0xff, 0xd8, 0xff, 0xe1, 0, 2 + 6 + tiff.length]);
  return new Uint8Array(Buffer.concat([head, Buffer.from("Exif\0\0"), tiff, Buffer.from([0xff, 0xd9])]));
}

test("PM-DOC-009 a photograph keeps the capture time its own metadata records, and a chosen time is said as chosen", () => {
  assert.equal(exifCapturedAt(jpeg("2026:12:20 14:05:09", "+02:00")), "2026-12-20T12:05:09.000Z");
  assert.equal(exifCapturedAt(jpeg("2026:07:20 14:05:09")), "2026-07-20T11:05:09Z");   // no offset: Sofia's summer clock
  assert.deepEqual(captureOf(jpeg("2026:12:20 14:05:00"), "2026-12-24T09:00"), { capturedAt: "2026-12-20T12:05:00Z", said: "20.12.2026 14:05 (от снимката)" });
  assert.deepEqual(captureOf(new Uint8Array([1, 2, 3]), "2026-12-24T09:00"), { capturedAt: "2026-12-24T07:00:00Z", said: "24.12.2026 09:00 (посочено от вас)" });
  assert.equal(captureOf(jpeg("2026:12:20 14:05:09").slice(0, 30), ""), null);
});

test("PM-MNT-014 a report names one place and what is wrong", () => {
  assert.deepEqual(reportOf("", " покрив ", " тече "), { commonPart: "покрив", description: "тече" });
  assert.deepEqual(reportOf("u1", "", "тече"), { unitId: "u1", description: "тече" });
  assert.ok("refused" in reportOf("u1", "покрив", "тече"));
  assert.ok("refused" in reportOf("", "", "тече"));
  assert.ok("refused" in reportOf("u1", "", " "));
});

test("PM-MNT-014 one's own reports show status, urgency class, due day and overdue as the API said", () => {
  const report = (over: object) => ({ defectReportId: "r", description: "тече", reportedOn: "2026-12-01", status: "REPORTED", overdue: false, photoDocumentIds: [], ...over }) as unknown as Parameters<typeof myDefectLines>[0][number];
  const [newer, older] = myDefectLines(
    [report({ commonPart: "покрив" }), report({ reportedOn: "2026-12-10", unitId: "u1", status: "TRIAGED", urgency: "URGENT", dueOn: "2026-12-12", overdue: true })],
    () => "ап. 3",
  );
  assert.deepEqual([newer.how, newer.status, newer.overdue], ["10.12.2026 · ап. 3 · спешен · срок 12.12.2026", "класифициран", true]);
  assert.deepEqual([older.how, older.status, older.overdue], ["01.12.2026 · покрив · още не е класифициран", "подаден", false]);
});

test("PM-MNT-014 a resident sees the photographs of their own reports, and no other document is asked for", () => {
  const reports = [{ photoDocumentIds: ["d1", "d2"] }] as unknown as Parameters<typeof ownPhoto>[0];
  assert.deepEqual([ownPhoto(reports, "d2"), ownPhoto(reports, "d3"), ownPhoto([], "d1")], [true, false, false]);
  assert.equal(photoHref("e/1", "d1"), "/my/building/e%2F1/defects/photo/d1");
  assert.ok(SHOWN_PHOTO.test("image/jpeg") && !SHOWN_PHOTO.test("image/svg+xml") && !SHOWN_PHOTO.test("text/html"));
  const route = readFileSync(new URL("../app/(resident)/my/building/[entranceId]/defects/photo/[documentId]/route.ts", import.meta.url), "utf8");
  assert.ok(route.indexOf("!ownPhoto(mine.data, documentId)) return") > 0 && route.indexOf("!ownPhoto(") < route.indexOf("/documents/{documentId}/content"));
});
