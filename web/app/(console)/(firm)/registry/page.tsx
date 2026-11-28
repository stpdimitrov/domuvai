import type { Metadata } from "next";
import NoEntrance from "@/app/(console)/NoEntrance";
import { entrances } from "@/lib/console";
import { unanswered } from "@/lib/refusal";
import { EntranceForm, PartyForm } from "./RegistryForms";

export const metadata: Metadata = { title: "Регистрации — Етаж" };

/**
 * Where an entrance and a party are registered (WEB-50). Every form is offered to whoever signs in: who may register an entrance
 * or a party is the API's (Rule: PM-SEC-001) — a refusal is shown in its words, nothing hidden by role. A party's entrance is
 * picked from the entrances the API lists for the person signed in (WEB-65); a list refused, unanswered or empty says so.
 */
export const dynamic = "force-dynamic";   // the list is read per request, as the person signed in — never at build

// Rule: PM-BOOK-011, PM-SEC-001
export default async function RegistryPage() {
  const listed = await entrances();
  // Rule: PM-BOOK-011 — the picker is handed each entrance's id and label, nothing else
  const choices = listed.kind === "ok" ? listed.entrances.map(({ id, label }) => ({ id, label })) : [];
  const unpicked = listed.kind !== "ok" ? unanswered(listed.kind === "unlisted" ? listed : null, "списъка на входовете")
    : choices.length === 0 ? <NoEntrance onRegistry />
    : undefined;
  return (
    <>
      <div className="topbar">
        <span className="meta">Входове и лица в книгата</span>
      </div>
      <EntranceForm />
      <PartyForm entrances={choices} unpicked={unpicked} />
    </>
  );
}
