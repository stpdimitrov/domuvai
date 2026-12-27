"use server";

import { api } from "@/lib/api/client";
import { asked, handed, type Asked, type Handed } from "@/lib/myAssistant";

const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string) : "");

/** A question to the entrance's assistant. Who may ask, and what may be read for them, is the API's (PM-AI-006). */
// Rule: PM-AI-011
export async function askAssistant(_: Asked, form: FormData): Promise<Asked> {
  const question = text(form, "question").trim();
  if (!question) return { refused: "Напишете въпроса си." };
  const r = await api.POST("/api/agent/entrances/{entranceId}/ask", {
    params: { path: { entranceId: text(form, "entrance") } }, body: { question },
  }).catch(() => null);
  return asked(question, r);
}

/** The interaction handed to the entrance's manager. */
// Rule: PM-AI-011
export async function askManager(_: Handed, form: FormData): Promise<Handed> {
  const interactionId = text(form, "interaction");
  const r = await api.POST("/api/agent/entrances/{entranceId}/escalations", {
    params: { path: { entranceId: text(form, "entrance") } }, body: { interactionId },
  }).catch(() => null);
  return handed(interactionId, r);
}
