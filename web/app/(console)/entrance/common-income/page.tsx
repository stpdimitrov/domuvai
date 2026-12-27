import { randomUUID } from "node:crypto";
import type { Metadata } from "next";
import { ActForm, type Field } from "@/app/(console)/ActForm";
import { api } from "@/lib/api/client";
import { entryLine, INTO, KIND } from "@/lib/commonIncome";
import { entranceAt, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { passedDecisions } from "../charges/decisions";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { recordIncome, recordUse } from "./actions";

export const metadata: Metadata = { title: "Приходи от общи части — Етаж" };

const choices = (labels: Record<string, string>) => Object.entries(labels).map(([value, label]) => ({ value, label }));

/**
 * The income from letting or advertising on common parts and its use (WEB-149). Rule: PM-FEE-020 — it is the
 * condominium's, never the manager's, and it is used only as a general assembly decides. Both deployment modes.
 * WEB-151: the recorded income and uses are listed as the API reads them, each decision by its label where one is read.
 */
// Rule: PM-FEE-020
export default async function CommonIncomePage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const decisions = view.kind === "ok" ? await passedDecisions(view.entrance.id) : null;
  const list = view.kind === "ok" ? await reach(() => api.GET("/api/money/entrances/{entranceId}/common-income", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const offers = decisions && "passed" in decisions ? decisions.passed.map((d) => ({ value: d.id, label: d.label })) : [];
  const decision: Field[] = [{ name: "decision", label: "Решение на общото събрание", options: offers }, { name: "other", label: "или идентификатор на друго решение" }];
  return (
    <EntranceShell view={view} title="Приходи от общи части">
      <div style={NOTE}>Приходите от наем или реклама върху общи части са на етажната собственост и се разходват по решение на общото събрание.</div>
      {decisions && "refused" in decisions && <div className="as-refused" role="alert" style={CARD}>{decisions.refused}</div>}
      {view.kind === "ok" && (
        <div style={CARD}>
          <div className="acct-title">Записани приходи и разходи</div>
          {!list?.data && <div className="as-refused" role="alert">{unansweredBy(list, "приходите от общите части")}</div>}
          {list?.data?.entries.length === 0 && <div>Няма записан приход или разход.</div>}
          <ul>
            {list?.data?.entries.map((e) => <li key={e.id} data-entry={e.id}>{entryLine(e, offers.find((o) => o.value === e.decisionId)?.label)}</li>)}
          </ul>
        </div>
      )}
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={recordIncome} hidden={{ entrance: view.entrance.id, key: randomUUID() }} title="Приход от общи части" button="Запиши прихода"
            hint="Посочете договора за наем или реклама, решението на общото събрание или и двете."
            fields={[
              { name: "kind", label: "Вид", options: choices(KIND) }, { name: "amount", label: "Сума в евро" },
              { name: "valueDate", label: "Постъпил на", type: "date" }, { name: "receivedInto", label: "Постъпил в", options: choices(INTO) },
              { name: "contractRef", label: "Договор" }, ...decision,
            ]} />
          <ActForm act={recordUse} hidden={{ entrance: view.entrance.id, key: randomUUID() }} title="Разход на приходите по решение" button="Запиши разхода"
            fields={[
              { name: "amount", label: "Сума в евро" }, { name: "valueDate", label: "Платен на", type: "date" },
              { name: "paidFrom", label: "Платен от", options: choices(INTO) }, ...decision, { name: "purpose", label: "За какво", type: "textarea" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}
