import type { Metadata } from "next";
import NoEntrance from "@/app/(console)/NoEntrance";
import { entrances } from "@/lib/console";
import { unanswered } from "@/lib/refusal";
import { consoleEntrance } from "@/lib/registry";
import { EntranceForm, PartyForm } from "./RegistryForms";
import Unattached from "./Unattached";

export const metadata: Metadata = { title: "Регистрации — Етаж" };

/**
 * Where an entrance and a party are registered (WEB-50). Every form is offered to whoever signs in: who may register an entrance
 * or a party is the API's (Rule: PM-SEC-001) — a refusal is shown in its words, nothing hidden by role. A party's entrance is
 * picked from the entrances the API lists for the person signed in (WEB-65); a list refused, unanswered or empty says so.
 * Opened from an entrance screen, `?entrance=` is that entrance, chosen in the picker (WEB-82, Rule: PM-BOOK-002).
 */
export const dynamic = "force-dynamic";   // the list is read per request, as the person signed in — never at build

// Rule: PM-BOOK-011, PM-SEC-001, PM-BOOK-002
export default async function RegistryPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[] }> }) {
  const [listed, query] = await Promise.all([entrances(), searchParams]);
  // Rule: PM-BOOK-011 — the picker is handed each entrance's id and label, nothing else
  const choices = listed.kind === "ok" ? listed.entrances.map(({ id, label }) => ({ id, label })) : [];
  const unpicked = listed.kind !== "ok" ? unanswered(listed.kind === "unlisted" ? listed : null, "списъка на входовете")
    : choices.length === 0 ? <NoEntrance onRegistry />
    : undefined;
  const at = consoleEntrance(query.entrance, choices);   // Rule: PM-BOOK-002 — the entrance the console is working in
  return (
    <>
      <div className="topbar">
        <span className="meta">Входове и лица в книгата</span>
      </div>
      <EntranceForm />
      <PartyForm entrances={choices} unpicked={unpicked} at={at} />
      <Unattached />
    </>
  );
}
