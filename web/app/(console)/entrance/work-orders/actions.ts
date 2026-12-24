"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { approvalOf, completionOf, decisionOf, orderOf, quoteOf, tenderSettingOf } from "@/lib/maintenance";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { accessOf, answerOf, escalationOf, mayorOrderOf, mayorRequestOf } from "@/lib/repairAccess";
import type { FormState } from "@/app/(console)/ActForm";
import { citedDocument } from "../documents";

/** A stand-in for the document not yet stored, while the other fields are judged. */
const ANY = "00000000-0000-0000-0000-000000000000";

type Answer = { data?: unknown; error?: unknown; response: Response };

/** The form's fields, and the ids its hidden ones carry. */
const read = (form: FormData) => {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  return { input, entranceId: input.entrance ?? "", workOrderId: input.order ?? "" };
};

/** One write: redirected to the screen when taken; otherwise the API's words, the form kept. */
async function asked(input: Record<string, string>, call: () => Promise<Answer>, act: string, what: string): Promise<FormState> {
  const answer = await reach(call);
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, act) : unknownOutcome(what) };
  const order = input.order ? `&order=${encodeURIComponent(input.order)}` : "";
  redirect(`/entrance/work-orders?entrance=${encodeURIComponent(input.entrance ?? "")}${order}&done=1`);
}

// Rule: PM-MNT-001, PM-SEC-001
export async function raise(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = orderOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/work-orders", { params: { path: { entranceId } }, body }),
    "заявите ремонт", "заявяването на ремонта");
}

// Rule: PM-MNT-003, PM-SEC-001
export async function takeUrgent(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, workOrderId } = read(form);
  const body = decisionOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/urgent-take", { params: { path: { entranceId, workOrderId } }, body }),
    "възложите неотложен ремонт", "възлагането");
}

// Rule: PM-MNT-001, PM-MNT-002, PM-MNT-003, PM-SEC-001
export async function recordDecision(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, workOrderId } = read(form);
  const body = decisionOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/assembly-decision", { params: { path: { entranceId, workOrderId } }, body }),
    "впишете решението", "вписването на решението");
}

// Rule: PM-SEC-001
export async function complete(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, workOrderId } = read(form);
  const body = completionOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/completion", { params: { path: { entranceId, workOrderId } }, body }),
    "запишете изпълнението", "записването на изпълнението");
}

// Rule: PM-MNT-013, PM-SEC-001
export async function attachQuote(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, workOrderId } = read(form);
  // the rest of the form is judged before a file is stored
  const early = quoteOf({ ...input, document: ANY });
  if ("refused" in early) return { input, refused: early.refused };
  // no kind names a quote: it is stored as a paper received (see the issue on evidence)
  const cited = await citedDocument(entranceId, input, form, { kind: "FILING" }, "/entrance/work-orders");
  if ("refused" in cited) return { input, refused: cited.refused };
  const body = quoteOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/tender/quotes", { params: { path: { entranceId, workOrderId } }, body }),
    "приложите оферта", "прилагането на офертата");
}

// Rule: PM-MNT-013, PM-SEC-001
export async function approveTender(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, workOrderId } = read(form);
  if (input.body === "BOARD") {
    const early = approvalOf({ ...input, document: ANY });
    if ("refused" in early) return { input, refused: early.refused };
    const { paperLocation, paperCustodian } = input;
    const cited = await citedDocument(entranceId, input, form, { kind: "PROTOCOL", paperLocation, paperCustodian }, "/entrance/work-orders");
    if ("refused" in cited) return { input, refused: cited.refused };
  }
  const body = approvalOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/tender/approval", { params: { path: { entranceId, workOrderId } }, body }),
    "одобрите офертата", "одобряването");
}

// Rule: PM-MNT-013, PM-SEC-001
export async function recordTenderSetting(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = tenderSettingOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/tender-settings", { params: { path: { entranceId } }, body }),
    "запишете правилото за офертите", "записването");
}

// Rule: PM-MNT-004, PM-SEC-001
export async function requestAccess(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = accessOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/access-requests", { params: { path: { entranceId } }, body }),
    "впишете искане за достъп", "вписването на искането");
}

// Rule: PM-MNT-004, PM-SEC-001
export async function answerAccess(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = answerOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/answer", { params: { path: { entranceId, requestId: input.request ?? "" } }, body }),
    "впишете отговора", "вписването на отговора");
}

// Rule: PM-MNT-004, PM-SEC-001
export async function escalateAccess(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = escalationOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/escalation", { params: { path: { entranceId, requestId: input.request ?? "" } }, body }),
    "впишете ескалацията", "вписването на ескалацията");
}

/** The refusal record and the request to the mayor; a new file is stored first and cited. */
// Rule: PM-MNT-004, PM-SEC-001
export async function requestMayor(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const early = mayorRequestOf({ ...input, document: ANY });
  if ("refused" in early) return { input, refused: early.refused };
  const cited = await citedDocument(entranceId, input, form, { kind: "FILING" }, "/entrance/work-orders");
  if ("refused" in cited) return { input, refused: cited.refused };
  const body = mayorRequestOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/mayor-request", { params: { path: { entranceId, requestId: input.request ?? "" } }, body }),
    "впишете искането до кмета", "вписването на искането");
}

// Rule: PM-MNT-004, PM-SEC-001
export async function recordMayorOrder(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const early = mayorOrderOf({ ...input, document: ANY });
  if ("refused" in early) return { input, refused: early.refused };
  const cited = await citedDocument(entranceId, input, form, { kind: "FILING" }, "/entrance/work-orders");
  if ("refused" in cited) return { input, refused: cited.refused };
  const body = mayorOrderOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/access-requests/{requestId}/mayor-order", { params: { path: { entranceId, requestId: input.request ?? "" } }, body }),
    "впишете заповедта на кмета", "вписването на заповедта");
}
