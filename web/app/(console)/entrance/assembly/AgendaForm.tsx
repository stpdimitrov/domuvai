"use client";

import { useActionState } from "react";
import { addAgendaItem, type AgendaState } from "./actions";

// The item types the law names (PM-VOTE-002, PM-VOTE-004), as the api names them. Which majority each takes,
// and whether counsel has confirmed it, is the api's to say when the item is added — never this list's.
const TYPES = [
  { value: "GENERAL", label: "общ въпрос" },
  { value: "EXTENSION", label: "надстрояване и пристрояване" },                  // Rule: PM-VOTE-003
  { value: "USEFUL_EXPENSE", label: "полезни разходи" },                         // Rule: PM-VOTE-005
  { value: "CREDIT", label: "вземане на кредит" },                               // Rule: PM-VOTE-005
  { value: "MAJOR_REPAIR", label: "основен ремонт" },                            // Rule: PM-VOTE-007
  { value: "MAJOR_RENEWAL", label: "основно обновяване" },                       // Rule: PM-VOTE-007
  { value: "ENERGY_EFFICIENCY", label: "мерки за енергийна ефективност" },       // Rule: PM-VOTE-007
  { value: "COMMON_PART_USE_RIGHT", label: "право на ползване или смяна на предназначението на общи части" },
  { value: "EXPULSION", label: "изключване на собственик, ползвател или обитател" },   // Rule: PM-VOTE-006
  { value: "ADVERTISING", label: "поставяне на рекламни съоръжения" },              // Rule: PM-VOTE-010
  { value: "DISTRICT_HEATING_OR_GAS", label: "присъединяване към топлоснабдяване или газоснабдяване" },   // Rule: PM-VOTE-010
  { value: "COMMON_PART_LETTING", label: "отдаване под наем на общи части" },       // Rule: PM-VOTE-010
  { value: "UTILITY_OR_EV_CHARGING", label: "присъединяване към водоснабдяване или електроснабдяване, зарядни точки за електромобили" },   // Rule: PM-VOTE-010
  { value: "DEBT_RELIEF", label: "опрощаване, отсрочване или разсрочване на задължения" },   // Rule: PM-VOTE-010
  { value: "BOARD_ELECTION", label: "избор на управителен съвет (управител)" },     // Rule: PM-VOTE-010
  { value: "MAINTENANCE_OUTSOURCING", label: "възлагане на поддържането на общите части на външни лица" },   // Rule: PM-VOTE-010
  { value: "RUNNING_COST_SPLIT", label: "разпределяне на разходите за управление и поддържане" },   // Rule: PM-VOTE-010
  { value: "PM_DELEGATION", label: "възлагане на управлението на професионален управител" },   // Rule: PM-GOV-010
  { value: "LUXURY_EXPENSE", label: "луксозни разходи" },                         // Rule: PM-MNT-001 — no majority confirmed yet: the api refuses it, naming the question
];

/**
 * The form for one agenda item (PM-GA-006, PM-VOTE-004). It works without a script: the server's action answers
 * either with the assembly's page, the item on its agenda, or with the api's refusal and the fields as they were filled.
 */
// Rule: PM-VOTE-006 (the respondent an expulsion names)
// Rule: PM-VOTE-008 (a works item marked necessary and urgent)
export default function AgendaForm({ entrance, assembly, parties }: { entrance: string; assembly: string; parties: string }) {
  const [state, act, pending] = useActionState<AgendaState, FormData>(addAgendaItem, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form">
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="assembly" value={assembly} />
      <label className="wide">
        Точка
        <input type="text" name="text" defaultValue={v.text} required maxLength={2000} />
      </label>
      <label className="wide">
        Вид
        <select name="itemType" defaultValue={v.itemType || "GENERAL"}>
          {TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}
        </select>
      </label>
      <label className="wide">   {/* Rule: PM-VOTE-006 — only an expulsion names one; the picker beside the form fills it */}
        Лице, което се изключва (само при изключване)
        <input type="text" name="respondent" list={parties} defaultValue={v.respondent} autoComplete="off" placeholder="идентификатор от книгата" />
      </label>
      <label className="wide">   {/* Rule: PM-VOTE-008 — only a major repair or renewal takes one; the GA may not then refuse it */}
        Необходим и неотложен разход — защо (само при основен ремонт или основно обновяване)
        <input type="text" name="necessaryReason" defaultValue={v.necessaryReason} maxLength={2000} placeholder="напр. течащ покрив над общото стълбище" />
      </label>
      <label className="check wide">   {/* Rule: PM-GA-017 — the drafter tags the item; the platform keeps no statutory list */}
        <input type="checkbox" name="absenteeEligible" defaultChecked={v.absenteeEligible === "on"} /> Допуска неприсъствено гласуване след заседанието, ако събранието реши да се проведе
      </label>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Добавя се…" : "Добави точка"}</button>
        <span className="as-hint">Мнозинството за точката, правото да я добавите и дали дневният ред е още отворен ги преценява системата по закона.</span>
      </div>
    </form>
  );
}
